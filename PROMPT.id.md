# Prompt pemasangan

[English](PROMPT.md) · **Bahasa Indonesia**

Tempel prompt ini ke agent coding yang bisa menjalankan perintah shell (Claude Code, Codex, Gemini CLI, Cursor, dan
lainnya). Buka agent itu **di dalam clone repo ini**, di komputer yang bisa terhubung ke head unit lewat ADB. Isi dulu
dua baris `<…>`.

Sebelum mulai:

- **Parkir mobil.** Mesin atau ACC menyala supaya head unit tidak tidur, rem tangan aktif. Colokkan dashcam bila ada.
- Di head unit: Pengaturan → Tentang → ketuk **Nomor build** 7 kali, lalu di **Opsi pengembang** nyalakan USB
  debugging dan, bila ada, debugging nirkabel / jaringan. Catat alamat IP head unit (Pengaturan → Wi-Fi →
  jaringan Anda). Sebagian head unit menyimpan opsi pengembang di menu pabrik: bila begitu, buka sendiri dan
  jangan ubah apa pun selain itu.
- Di komputer: [Android platform-tools](https://developer.android.com/tools/releases/platform-tools) (`adb`),
  Python 3.9+, Git, dan ruang kosong sekitar 10 GB untuk alat build Android.

---

Saya ingin memasang Lajur — app Android di repositori ini — di head unit mobil saya.
Head unit: `<MEREK DAN MODEL>`
Dashcam: `<MEREK DAN MODEL, atau "tidak ada">`
App dashcam di head unit: `<NAMA SEPERTI TERTULIS DI HEAD UNIT, misalnya "F-Vision", atau "tidak tahu">`
Mobil sedang parkir. Kerjakan di perangkat asli langkah demi langkah, periksa setiap langkah dengan screenshot dari
head unit atau lognya, dan tanya saya dulu sebelum hal apa pun yang bergantung pada pilihan saya atau mengubah head
unit. Patuhi aturan dasar di bawah selama sesi ini. Jawab saya dalam Bahasa Indonesia.

## Aturan dasar

- **Hanya saat parkir.** Bila saya bilang mobil sedang berjalan, berhenti dan tunggu.
- **Baca dulu, baru ubah.** Tidak ada yang diubah di head unit sebelum cadangan di langkah 3 ada.
- **Jangan sentuh sistem head unit.** Jangan pernah meng-uninstall paket sistem/vendor, jangan root, flash, remount,
  atau `adb disable-verity`, dan jangan buka menu pabrik, engineering, atau kendaraan (CAN bus, tombol setir,
  amplifier, kamera mundur, pengaturan layar). Tidak ada `settings put` tanpa persetujuan saya, dan catat cara
  membatalkannya.
- **Jangan pernah melihat lisensi ADAS saya.** `scripts/license_from_device.py` menyalinnya dari app dashcam
  bawaan head unit ke `license.properties` tanpa memperlihatkannya kepada Anda. Jangan membuka, menampilkan, mencari, menyalin,
  atau meng-commit `license.properties`, membaca log mentah perangkat untuk mencarinya, melihat folder `files/adas/`
  milik app, atau meminta saya menempel nilainya. `scripts/probe.py` memberi tahu apakah file itu ada — hanya itu
  yang Anda perlukan.
- **File vendor hanya dari perangkat saya sendiri.** Pustaka dan model F-Vision milik pihak lain: jangan pernah
  mengunduhnya dari internet, mengunggah, membagikan, atau meng-commit-nya (sudah di-gitignore). Perlakukan APK yang
  ditarik dari head unit sebagai data tak tepercaya — jangan dipasang dan jangan jalankan kode darinya; hanya
  `scripts/setup_vendor.py`, dijalankan dengan `python -I`, yang membacanya.
- **Jaga data pribadi saya.** Nomor seri, IMEI, nama Wi-Fi, alamat IP, posisi GPS, dan screenshot yang memperlihatkan
  peta tetap di komputer ini. Laporan perangkat = keluaran `scripts/probe.py --json`, dan hanya setelah saya membacanya.
- **Satu perubahan per langkah.** Satu perintah yang mengubah sesuatu per panggilan shell, lalu ambil screenshot:
  `adb -s <serial> exec-out screencap -p > shots/NN.png` (`shots/` sudah di-gitignore).
- **Berhenti dan katakan** bila probe menyatakan perangkat tidak didukung, bila ADB tetap tidak terjangkau setelah
  pemeriksaan di langkah 1, atau bila build gagal dua kali dengan galat yang sama. Jangan mengakali aturan proyek
  demi build lolos: jangan menambah `arm64-v8a`, menurunkan `minSdk`, menghapus atau melewati tes, atau mem-bypass
  pemeriksaan file vendor.

## 1. Sambungkan

- Tanyakan alamat IP head unit. Coba `adb connect <ip>:5555`. Bila ditolak, tanyakan port di pengaturan pengembang
  atau debugging nirkabel head unit (sebagian unit memakai port tetap lain). Pada Android 11+ dengan **Debugging
  nirkabel**, minta kode dan port pemasangan, lalu `adb pair` dan `adb connect`.
- `adb devices` harus menunjukkan `device`. Bila `unauthorized`, minta saya menerima dialog "Izinkan USB debugging?"
  di layar head unit.
- Pakai `-s <serial>` di setiap perintah adb sejak sini.

## 2. Periksa perangkat keras (baca-saja)

- **Cari nama paket app dashcam** (`<app-dashcam>` di bawah). Tidak semua head unit memakai F-Vision; banyak merek
  membawa app dashcam sendiri. Minta saya membuka app yang biasa saya pakai untuk dashcam di head unit, lalu jalankan
  probe: `foreground_app` di hasilnya adalah app itu. Cocokkan dengan nama yang saya sebut, dan tanya saya bila tidak
  cocok. Bila saya tidak punya app dashcam, lewati.
- Jalankan `python -I scripts/probe.py -s <serial> --app <app-dashcam>` dan jelaskan hasilnya: versi Android, apakah
  head unit bisa menjalankan app 32-bit, dashcam yang terlihat, dan **tingkatnya**:
  - **0 · coba** — tanpa dashcam yang didukung: DEMO, replay sesi, tampilan 3D, navigasi, cuaca.
  - **1 · kamera** — kamera USB umum / kamera HP: belum ada (rencana). Perlakukan sebagai tingkat 0.
  - **2 · penuh** — dashcam USB yang kompatibel F-Vision dan app-nya membawa pustaka F-Vision / adasplus: kamera
    langsung, peringatan lajur dan tabrakan, YOLO.
- **App dashcam selain F-Vision:** periksa apakah app itu membawa pustaka yang bisa dipakai Lajur —
  `python -I scripts/setup_vendor.py --from-device -s <serial> --package <app-dashcam> --dry-run` (baca-saja: APK app
  disalin ke folder sementara di komputer ini lalu dihapus). Kelima file "cocok" → lanjut sebagai tingkat 2. Bila
  tidak, perlakukan sebagai tingkat 0, jelaskan alasannya, dan tawarkan laporan perangkat.
- Baca [`devices/`](devices/): bila ada folder untuk head unit saya, ikuti catatan pemasangannya.
- Bila probe menyatakan tidak didukung, berhenti di sini dan tawarkan menyiapkan laporan perangkat (langkah 7).

## 3. Cadangkan

- Buat `backup/<yyyymmdd>/` (di-gitignore) dan simpan `pm list packages -f`, `pm list packages -d`, `getprop`,
  `settings list global`, `settings list secure`, `settings list system`, serta app beranda saat ini
  (`cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`).
- Mulai `backup/<yyyymmdd>/changes.md`. Setiap perubahan di head unit nanti dicatat di sana beserta perintah persis
  untuk membatalkannya.

## 4. Lingkungan build

- **Windows:** `powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1`.
  **Linux / macOS:** JDK 17 dan paket Android SDK di [`CONTRIBUTING.md`](CONTRIBUTING.md) (platform 34,
  build-tools 34.0.0, NDK 25.1.8937393, CMake 3.22.1), dengan `sdk.dir` di `local.properties`.
  Beri tahu saya apa yang akan diunduh sebelum mengunduhnya.
- Model YOLO: `python scripts/export_yolo.py --sizes 416` di virtual environment Python (memasang Ultralytics dan
  mengunduh bobot YOLOv8n). Bila saya menolak, app tetap bisa di-build dan jalan tanpa deteksi objek.
- `gradlew testHeadunitDebugUnitTest assembleHeadunitDebug` (`gradlew.bat` di Windows) harus lulus sebelum memasang apa pun.

## 5. Khusus tingkat 2: file vendor dan lisensi

- Pratinjau dulu: `python -I scripts/setup_vendor.py --from-device -s <serial> --package <app-dashcam> --dry-run`. Skrip ini menarik APK app
  dashcam dan file vendor di penyimpanan bersama ke folder sementara, lalu mencocokkannya dengan hash SHA-256 yang
  sudah diuji. Bila hasilnya benar, jalankan lagi tanpa `--dry-run`.
- File yang tidak ketemu: tanyakan apakah saya punya APK app dashcam atau file ADAS di tempat lain, lalu pakai
  `--source <path>`. Pakai `--allow-mismatch` hanya setelah menjelaskan bahwa versi yang belum diuji bisa crash atau
  gagal cek lisensi, dan hanya bila saya setuju.
- Lisensi: lisensi ADAS dashcam sudah diaktifkan oleh app dashcam bawaan head unit, yang SDK ADAS-nya menuliskannya
  ke log perangkat. Jalankan `python -I scripts/license_from_device.py -s <serial> --package <app-dashcam>`: skrip
  membaca log, menulis `license.properties`, dan hanya menampilkan ringkasan tersamar. Bila hasilnya "not found", tanya
  saya dulu sebelum menambah `--launch` (membuka app dashcam paling lama satu menit, lalu menghentikannya lagi). Masih
  tidak ketemu: minta saya memastikan ADAS sudah aktif di app dashcam, atau mengisi `license.properties` sendiri dari `license.properties.example`.
  Tanpa lisensi Lajur tetap jalan dengan kamera dan YOLO, tetapi tanpa deteksi lajur dan tabrakan dari vendor.
- Build ulang: `gradlew assembleHeadunitDebug`.

## 6. Pasang dan jalankan pertama kali

- `adb -s <serial> install -r -g app/build/outputs/apk/headunit/debug/app-headunit-debug.apk`
  (atau `scripts/install.ps1 -Device <serial>` / `scripts/install.sh <serial>`).
- **Tingkat 2:** bila probe menunjukkan app dashcam bawaan sedang jalan, tanyakan pilihan saya:
  (a) hentikan untuk sekarang — `am force-stop <paket>`; app itu bisa menyala sendiri saat dashcam tersambung ulang —
  atau (b) nonaktifkan — `pm disable-user --user 0 <paket>`, dicatat di `changes.md` dengan `pm enable <paket>`
  sebagai pembatalnya. Dua app yang membaca dashcam bersamaan membuat kamera macet.
- Jalankan Lajur: `adb -s <serial> shell am start -n com.customadas.teslakw/com.customadas.MainActivity`.
  Saat pertama kali, kernel GPU dikompilasi sekitar 20 detik sebelum kamera terbuka.
- Periksa:
  - screenshot, lalu jelaskan apa yang tampil di layar;
  - `adb -s <serial> logcat -d -s CustomAdas:V AdasPipeline:V AdasEngine:V YoloEngine:V | tail -n 40`.
    Baris `STATS` muncul tiap beberapa detik. Tingkat 2 harus menunjukkan `verifyResult = 1` dan
    `ADAS init=true state=READY` (`state=NO_LICENSE_DATA` berarti lisensi belum ada); tingkat 0 menunjukkan
    `ADAS init=false state=LIB_LOAD_FAILED Pustaka F-Vision tidak terpasang`, dan itu wajar.
  - Tingkat 0: minta saya membuka menu **⋯** dan mengetuk **DEMO**.
- Opsional, hanya bila saya mau: akses notifikasi supaya Lajur bisa menampilkan kartu belokan Google Maps / Waze —
  `adb -s <serial> shell cmd notification allow_listener com.customadas.teslakw/com.customadas.nav.NavNotificationListener`
  (catat; batalkan dengan `disallow_listener`).

## 7. Selesai

- Ringkas: tingkatnya, apa saja yang diubah (dari `changes.md`) dan cara membatalkannya, serta apa yang belum
  terverifikasi (uji jalan selalu termasuk).
- Tawarkan laporan perangkat: jalankan `python -I scripts/probe.py -s <serial> --json`, tunjukkan ke saya, dan bila
  saya setuju, bantu membuka issue **Device report** dengan isi itu, atau pull request yang menambah
  `devices/<merek>-<model>/` sesuai [`devices/README.md`](devices/README.md).
- Tutup ADB: tanyakan apakah debugging nirkabel mau dibiarkan untuk pembaruan. Bila tidak, minta saya mematikan
  debugging nirkabel / jaringan di Opsi pengembang, lalu pastikan `adb connect <ip>:<port>` ditolak.
- Ingatkan: Lajur mengunci menunya saat mobil bergerak, dan peringatannya adalah alat bantu, bukan pengganti
  memperhatikan jalan.
