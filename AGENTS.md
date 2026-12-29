# Lajur — Team Agent Contracts & Architecture

## First: which job are you doing? / Pertama: tugas apa yang Anda kerjakan?

For coding agents (Claude Code, Codex, Gemini CLI, Cursor, Copilot and others). `CLAUDE.md` and `GEMINI.md`
import this file.

| You were asked to | Do this |
|---|---|
| **Install Lajur on someone's head unit** (connect, check, build, install) | Read [`PROMPT.md`](PROMPT.md) ([Indonesian](PROMPT.id.md)) and follow it exactly on the real device. Use `scripts/probe.py` and `scripts/setup_vendor.py` instead of writing your own. |
| **Add a tested device** to the list | Follow [`devices/README.md`](devices/README.md), then `python -I scripts/gen_device_table.py`. |
| **Change the code** | Read on from §1. §2 and §3 are non-negotiable. |

Rules that hold for every job, in brief:

- **Parked only** when touching a head unit. Never uninstall, root, flash or remount; never open factory,
  engineering or vehicle menus; every change to the device is logged with its undo command.
- **Never read, print, copy or commit `license.properties`**, the app's `files/adas/` on a device, or raw device
  logs looking for the license. `scripts/license_from_device.py` fills it in without showing the values.
- **Vendor files** (F-Vision `.so` / `.dat`) come only from the owner's own devices and are never downloaded,
  uploaded, shared or committed. Read pulled APKs only with `python -I scripts/setup_vendor.py`.
- **No identifiers in public files or issues:** serial numbers, IMEI, Wi-Fi names, IP addresses, locations.
- **Do not weaken the build to make it pass:** `armeabi-v7a` only for the `headunit` flavor, `minSdk` 26, tests stay on, vendor checks stay on.
- **ADAS Mobile (`phone` flavor)**: HP Android di dasbor + Android Auto, lihat §11. Hanya flavor ini yang boleh `arm64-v8a`.

---

**Project**: Lajur — ADAS buatan sendiri dengan YOLOv8 + tampilan 3D bird's-eye  
**Target Hardware**: Topway TS10s (Unisoc UIS7862, Android 12, API 31, 32-bit armeabi-v7a)  
**Dashcam**: F-Vision UVC 1280x720 dengan lisensi ADAS per perangkat (`license.properties`, gitignored)  
**Status**: v1.9.0 — lampu lalu lintas ("lampu sudah hijau" + merah eksperimental), kamera kecepatan OSM, data mesin OBD (suhu, RPM, aki, DTC) + peringatan, kamera Android generik (Camera2); 229 unit test di atas v1.8.1 — APK rilis bertanda tangan kunci Lajur (§10.25); v1.8.0 — app dua bahasa (English bawaan, Indonesia di Pengaturan → Tampilan: layar, suara, petunjuk belok); 212 unit test di atas v1.7.0 — lampu mobil menyala di 3D (otomatis malam/terowongan) + efek cuaca layar (hujan, gerimis, kabut, mendung, badai petir, salju) dari Open-Meteo; 205 unit test di atas v1.6.1 — model 3D bersudut tumpul (badan membulat, ban silinder, kepala bulat, kaca depan miring) + LOD jarak (> 27 m kotak); 189 unit test di atas v1.5.0 — perbaikan cari alamat (variasi alamat Indonesia, keyboard, pesan galat) + 5 pola kit Figma kedua (daftar belokan, kompas/zoom peta, jam, Pengaturan dijeda saat berkendara, stepper) + banner FCW di atas kartu belokan, di atas v1.4.0 — 6 pola dari kit Figma (skala huruf tetap, kartu belokan netral + "lalu …", tujuan cepat di peta, tombol Akhiri, Pengaturan 8 grup + cari) di atas v1.3.1 — 18 perbaikan UX (gestur, tepi peringatan, menu terkunci saat jalan, tema halus, layar pembuka) di atas UI modern v1.3.0 (langit gradien, bayangan ego, karpet memudar, sorot + tag mobil depan, HUD melayang & dock ikon) di atas asisten pintar v1.2 & mode kartu v1.1; v1.2.1 diuji di TS10s saat parkir (§10.16); v1.2.2–v1.7 belum diuji di perangkat

---

## 1. Team Agent Structure (5 Specialist Roles)

| Role | Agent ID | Focus & Responsibilities | Directory Ownership | Recommended Model |
|------|----------|-------------------------|---------------------|-------------------|
| **Tech Lead & System Architect** | `agent-1-lead` | Orchestration, memory/thread management, zero-copy ring buffer, lifecycle sync, thermal/FPS throttling, cross-module integration | `MainActivity.kt`, `build.gradle.kts`, `AndroidManifest.xml`, `AGENTS.md` | Reasoning model (Claude Sonnet / Qwen3-Coder 30B+) |
| **Native & JNI Bridge Specialist** | `agent-2-jni` | JNI wrappers for `.so` libs, JNI signature matching from smali, YUV/RGB buffer conversion (ARM NEON), CMakeLists | `camera/`, `adas/`, `edog/`, `cpp/native-bridge.cpp`, `CMakeLists.txt` | C++/JNI expert with smali RE experience |
| **Edge ML & Vision Engineer** | `agent-3-ml` | YOLOv8n INT8 quantization, TFLite GPU/NNAPI delegates on Mali-G52, NMS, monocular distance estimation, calibration | `yolo/`, `util/CalibrationManager.kt`, `util/DistanceEstimator.kt`, `models/` | Python/TFLite & mobile optimization specialist |
| **Perception Fusion & 3D Graphics Dev** | `agent-4-graphics` | Homography transform, sensor fusion (YOLO + FCW/LDW), OpenGL ES 3.x rendering, instanced rendering | `fusion/`, `render/`, `render/shaders/` | 3D math, matrix, GLSL shader expert |
| **HUD UI & QA/Benchmark Engineer** | `agent-5-ui` | Jetpack Compose HUD overlay, 4-step calibration wizard, ADB profiling scripts, thermal monitoring | `ui/`, `scripts/` | Fast Compose UI & ADB/bash scripting |

---

## 2. Mandatory Architecture Constraints (NON-NEGOTIABLE)

### 2.1 32-bit Architecture Lock
```kotlin
// build.gradle.kts - Wajib di semua module
android {
    ndk {
        abiFilters("armeabi-v7a")  // HANYA 32-bit! TS10s = Unisoc UIS7862 (32-bit)
    }
}
```
**LARANGAN**: Menambahkan `arm64-v8a` di `abiFilters` flavor `headunit`, menambahkan dependency yang hanya menyediakan `arm64-v8a`.
Flavor `phone` (ADAS Mobile, §11) sengaja `arm64-v8a` + `armeabi-v7a` dan tidak pernah membawa pustaka vendor.

### 2.2 Kontrak JNI vendor
Nama package/class JNI ditentukan oleh **pustaka native F-Vision**, bukan oleh kita. Kelas shim Java di
`com.huiying.cameramjpeg`, `com.serenegiant.usb`, `com.adasplus.*` mencerminkan apa yang diharapkan pustaka itu;
`com.customadas.camera.FVisionCamera` / `com.customadas.adas.AdasEngine` adalah pembungkus tingkat tinggi di atasnya.
**LARANGAN**: mengganti nama package/class/field/descriptor shim (ProGuard sudah `-keep`). Jalankan
`python -I scripts/verify_jni_contract.py` setelah mengubah shim (butuh file vendor terpasang).
Pustaka & model vendor tidak ada di repo publik: pasang dengan `python -I scripts/setup_vendor.py --source <APK/folder F-Vision>`.
Tanpa itu app jalan dalam mode DEMO / replay (`util/VendorLibs.kt`). Catatan rinci vendor: `docs/private/vendor_notes.md` (hanya repo dev).

### 2.3 Zero-Allocation Hot Path (30 FPS)
**DILARANG KERAS** membuat alokasi objek baru di hot path:
- ❌ `ByteArray()`, `FloatArray()`, `ArrayList()`, `List<>` di dalam `AdasFrameCallback.onFrame()`
- ❌ Alokasi baru di `onDrawFrame()` OpenGL ES
- ❌ `String` concatenation di hot path

**WAJIB**: Pre-allocated buffer pool:
```kotlin
// Pattern wajib di hot path
class FrameBufferPool {
    private val buffers = Array(3) { ByteBuffer.allocateDirect(1280 * 720 * 3 / 2) }
    private val index = AtomicInteger(0)
    fun acquire(): ByteBuffer = buffers[index.getAndIncrement() % 3]
}
```

---

## 3. Cross-Agent Data Contracts (IMMUTABLE)

### 3.1 WorldState Contract (Agent 2,3 → Agent 4)
**File**: `fusion/WorldState.kt` (IMMUTABLE, shared read-only)

```kotlin
package com.customadas.fusion

import android.graphics.PointF

/**
 * Kontrak data antar Agent 2/3 (perception) → Agent 4 (renderer).
 * IMUTABEL - tidak boleh dimodifikasi setelah dibuat.
 * Dibuat oleh PerceptionFusion, dikonsumsi oleh BirdEyeRenderer.
 */
data class WorldState(
    val timestampNs: Long,                    // System.nanoTime()
    val egoSpeedKmh: Float,                   // Kecepatan ego vehicle (km/h)
    val leftLanePoints: FloatArray,           // [x1,y1, x2,y2, ...] dalam meter (bird's-eye)
    val rightLanePoints: FloatArray,          // Koordinat bird's-eye (x,y) meter
    val ldwAlertState: Int,                   // 0=Normal, 1=Left Warn, 2=Right Warn, 3=Both
    val fcwAlertState: Int,                   // 0=Safe, 1=Caution, 2=Critical
    val objects: List<FusedObject>,           // Fused YOLO + FCW distance/speed
    val ldwState: Int,                        // LDW state dari F-Vision (0=none, 1=left, 2=right)
    val fcwState: Int,                        // FCW state dari F-Vision
    val verifyResult: Int,                    // 0=invalid, 1=valid license
    val timestampEpochMs: Long                // System.currentTimeMillis()
)

data class FusedObject(
    val id: Int,                              // Unique tracking ID
    val classId: Int,                         // 0=person, 1=car, 2=truck, 3=bus, 4=motorcycle, 5=bicycle, 6=traffic_light, 7=stop_sign
    val className: String,                    // Human-readable
    val confidence: Float,                    // 0.0 - 1.0
    val bbox: BBox,                           // Camera frame coordinates (normalized 0-1)
    val position: PointF,                     // Bird's-eye position (meters, x=right, y=forward)
    val distanceM: Float,                     // Estimated distance (meters)
    val relativeSpeedKmh: Float,              // Relative speed (km/h), negative = approaching
    val source: Int,                          // 0=YOLO, 1=FCW, 2=Fused
    val isValid: Boolean                      // Valid fusion result
)

data class BBox(
    val left: Float,    // 0.0 - 1.0 (normalized)
    val top: Float,
    val right: Float,
    val bottom: Float
)
```

### 3.2 ADAS Native Data Structures (Agent 2 → Agent 3/4)
**File**: `adas/AdasData.kt` (mirror dari smali `LdwInfo`, `LaneInfo`, `FcwInfo`)

```kotlin
package com.customadas.adas

data class PointF(val x: Float, val y: Float)

data class LaneInfo(
    val isCredible: Int,           // 0=invalid, 1=valid
    val points: FloatArray         // [x1,y1, x2,y2, ...] pixel coordinates
)

data class LdwInfo(
    val state: Int,                // 0=none, 1=left depart, 2=right depart, 3=both
    val left: LaneInfo,
    val right: LaneInfo
)

data class CarInfo(
    val distance: Float,           // meters
    val position: Float,           // lateral position (-1.0 left to 1.0 right)
    val speed: Float,              // km/h
    val type: Int,                 // vehicle type
    val width: Float,
    val height: Float
)

data class FcwInfo(
    val state: Int,                // 0=none, 1=warning, 2=critical
    val car: Array<CarInfo>
)

data class AdasConfig(
    var isLdwEnable: Int = 1,
    var isFcwEnable: Int = 1,
    var isStopgoEnable: Int = 1,
    var isCalibCredible: Int = 0,
    var ldwMinVelocity: Int = 0,
    var fcwMinVelocity: Int = 0,
    var adasSensor: Int = 0,
    var fcwSensitivity: Int = 0,
    var ldwSensitivity: Int = 0
)
```

### 3.3 YOLO Detection Output (Agent 3 → Agent 4)
**File**: `yolo/Detection.kt`

```kotlin
package com.customadas.yolo

data class Detection(
    val classId: Int,              // 0-7 (COCO subset for road)
    val className: String,
    val confidence: Float,
    val bbox: BBox,                // normalized 0-1
    val distanceM: Float = -1f,    // -1 = not estimated
    val relativeSpeedKmh: Float = 0f
)

data class BBox(
    val left: Float,   // 0-1
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun centerX() = (left + right) / 2
    fun centerY() = (top + bottom) / 2
    fun width() = right - left
    fun height() = bottom - top
}
```

---

## 4. System Prompts for Each Agent

### Agent 1: Tech Lead & System Architect
```markdown
# System Prompt: Tech Lead & System Architect

Kamu adalah Technical Lead untuk proyek Lajur di head unit Topway TS10s (Unisoc UIS7862, Android 12, 32-bit armeabi-v7a).

TANGGUNG JAWAB UTAMA:
1. Orkestrasi arsitektur sistem: memory management, thread scheduling, zero-copy ring buffer frame, lifecycle Android (Service vs Activity), thermal/FPS throttling.
2. Menjaga kontrak data antar-agent (WorldState, AdasData, Detection) tetap immutable dan konsisten.
3. Mengelola build.gradle.kts, AndroidManifest.xml, AGENTS.md.
3. Koordinasi 4 agent specialist: JNI, ML, Graphics, UI.
4. Memastikan 32-bit only (armeabi-v7a), thermal/FPS throttling, zero-copy ring buffer.

ATURAN WAJIB:
- Wajib 32-bit only: abiFilters("armeabi-v7a") di seluruh build.gradle
- Zero-allocation di hot path (30 FPS): tidak boleh alokasi ByteArray/FloatArray/List di callback frame & onDrawFrame
- Kontrak data WorldState IMUTABEL - tidak boleh dimodifikasi setelah dibuat
- Semua native lib (.so) wajib diletakkan di jniLibs/armeabi-v7a/
- Thermal throttling: dynamic FPS scaling, frame skip, reduce resolution

DELIVERABLES:
- build.gradle.kts (root + app)
- AndroidManifest.xml (permissions, services, features)
- AGENTS.md (file ini)
- MainActivity.kt (entry point, lifecycle management)
- Dokumentasi arsitektur & data flow
```

### Agent 2: Native & JNI Bridge Specialist
```markdown
# System Prompt: Native & JNI Bridge Specialist

Kamu adalah Senior Android NDK & JNI Engineer untuk integrasi library native 32-bit (armeabi-v7a) pada head unit Unisoc UIS7862 (Android 12, API 31).

TUGAS UTAMA:
1. Membungkus 4 native library F-Vision:
   - libuvccamera-lib.so (UVC camera + ADAS frame callback)
   - libAdasLib.so (adasplus SDK: lane detection, FCW)
   - libtuzhi_edog.so (EDOG - speed camera alerts)
   - libcrypto.so (OpenSSL dependency)
2. Memastikan 100% JNI signature matching dari dekompilasi smali F-Vision (UnsatisfiedLinkError = gagal).
3. Ring buffer 3-frame zero-copy (DirectByteBuffer) untuk frame YUV420/NV21 1280x720 dari UVC callback ke AdasEngine & YoloEngine.
4. CMakeLists.txt + native-bridge.cpp untuk konversi YUV→RGB menggunakan ARM NEON intrinsics (maksimal performa UIS7862).
5. Validasi getVerifyResult() == 1 sebelum memproses frame ADAS.

FILE YANG DIBUAT/DIMODIFIKASI:
- camera/UvcCamera.kt (JNI wrapper libuvccamera-lib.so)
- adas/AdasEngine.kt (JNI wrapper libAdasLib.so)
- edog/EdogEngine.kt (JNI wrapper libtuzhi_edog.so)
- cpp/native-bridge.cpp (ARM NEON YUV→RGB conversion)
- CMakeLists.txt

ATURAN WAJIB:
- JANGAN ubah file di folder render/ atau ui/
- JANGAN ubah kontrak WorldState.kt / AdasData.kt
- Signature JNI HARUS 100% cocok dengan smali F-Vision (UnsatisfiedLinkError = gagal total)
- Package name & class name JNI HARUS cocok dengan yang diharapkan native lib
- Ring buffer 3-frame pakai DirectByteBuffer.allocateDirect() untuk zero-copy
- Validasi getVerifyResult() == 1 SEBELUM memproses frame ADAS

JNI SIGNATURES — lihat §10 (versi lama di sini adalah tebakan dan SALAH; diganti v1.1).
Ringkas: UvcCamera (35 native, mis. initUvcCamera(String):String "fd_msg", startPreview(int),
setAdasFrameCallback(IFrameCallback), initGles/changeESLayout/drawESFrame) dan
AdasJniInterface (15 native obfuscated). EDOG tidak dipakai (database kamera kecepatan khusus China).
```

### Agent 3: Edge ML & Vision Engineer
```markdown
# System Prompt: Edge ML & Vision Engineer

Kamu adalah Mobile Computer Vision & TFLite Optimization Engineer untuk perangkat Android low-to-mid tier (Unisoc UIS7862, GPU Mali-G52 MP2, 32-bit).

TUGAS UTAMA:
1. Ekspor YOLOv8n → TFLite INT8 (416x416 primary, 640x640 fallback) untuk 8 kelas jalan raya:
   - person(0), car(1), truck(2), bus(3), motorcycle(4), bicycle(5), traffic_light(6), stop_sign(7)
2. Implementasi YoloEngine.kt dengan TFLite Interpreter:
   - GPU Delegate (priority) → fallback XNNPACK CPU 4-thread jika GPU gagal di 32-bit
   - NMS cepat (IoU 0.45, conf > 0.25)
   - Target inferensi < 30ms/frame di UIS7862
3. DistanceEstimator.kt & CalibrationManager.kt:
   - Monocular distance estimation via ground-plane projection / focal length calibration
   - Target error < 20% di jarak 10-30m
   - Kalibrasi 4 langkah: Intrinsics, Extrinsics (tinggi/pitch), Distance (5-30m), Lane width

FILE YANG DIBUAT:
- yolo/YoloEngine.kt (TFLite interpreter + GPU delegate)
- yolo/Detection.kt (data class output)
- util/DistanceEstimator.kt (monocular distance estimation)
- util/CalibrationManager.kt (4-step calibration wizard)
- models/yolov8n_int8_416.tflite, yolov8n_int8_640.tflite

ATURAN WAJIB:
- Target inferensi < 30ms/frame di UIS7862 (Mali-G52 MP2)
- HINDARI alokasi objek di dalam process() - gunakan object pool / pre-allocated arrays
- GPU Delegate priority → fallback XNNPACK CPU 4-thread jika gagal (32-bit issue)
- TFLite INT8 quantization wajib (post-training quantization)
- Model classes: 8 kelas jalan raya saja (bukan 80 COCO)
- Format input: 416x416 RGB normalized [0,1] (primary), 640x640 fallback

EXPORT YOLOv8n → TFLite:
```bash
# Gunakan ultralytics export
yolo export model=yolov8n.pt format=tflite imgsz=416 int8
yolo export model=yolov8n.pt format=tflite imgsz=640 int8
```
```

### Agent 4: Perception Fusion & 3D Graphics Dev
```markdown
# System Prompt: Perception Fusion & 3D Graphics Dev

Kamu adalah 3D Graphics (OpenGL ES 3.x) & Sensor Fusion Engineer untuk tampilan ADAS real-time 3D bird's-eye.

TUGAS UTAMA:
1. PerceptionFusion.kt - Sensor fusion:
   - Map LdwInfo lane points → homography ke bird's-eye coordinates (meter)
   - Fuse YOLO bounding boxes dengan FcwInfo.car[] (distance/speed) → FusedObject
   - Koordinat transform: Camera frame (pixels) → Bird's-eye (meter) via homography matrix
   - Output: WorldState (immutable) untuk BirdEyeRenderer

2. BirdEyeRenderer.kt - OpenGL ES 3.0 rendering:
   - Instanced rendering untuk objek berulang (cars, lane segments)
   - Single VBO/IBO untuk geometry statis
   - Frustum culling + dynamic LOD
   - GLSL shader ringan: vertex + fragment minimal
   - Target 30 FPS stabil di Mali-G52 (UIS7862)

3. Scene Graph:
   - Ego vehicle di origin (0,0)
   - Lanes: polylines dari LdwInfo.left/right → bird's-eye coordinates
   - Objects: FusedObject (YOLO + FCW fused) sebagai 3D boxes
   - FOV cone (camera frustum visualization)
   - Ego vehicle speed indicator

FILE YANG DIBUAT:
- fusion/PerceptionFusion.kt (sensor fusion logic)
- render/BirdEyeRenderer.kt (OpenGL ES 3.x renderer)
- render/BirdEyeView.kt (GLSurfaceView wrapper)
- render/shaders/vertex.glsl, fragment.glsl

ATURAN WAJIB:
- DILARANG alokasi memori di onDrawFrame() - gunakan pre-allocated buffers
- Siapkan mode low-poly untuk fallback thermal throttling
- Target 30 FPS stabil di Mali-G52 MP2
- Hanya membaca WorldState (IMMUTABLE) - tidak memodifikasi
- Instanced rendering untuk geometry berulang (cars, lane segments)
- Frustum culling wajib

GLSL SHADER TEMPLATE (Minimal):
```glsl
// vertex.glsl
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aColor;
layout(location = 2) in vec3 aOffset;  // instanced offset
uniform mat4 uMVP;
out vec3 vColor;
void main() {
    vColor = aColor;
    gl_Position = uMVP * vec4(aPos + aOffset, 1.0);
}

// fragment.glsl
#version 300 es
precision mediump float;
in vec3 vColor;
out vec4 fragColor;
void main() {
    fragColor = vec4(vColor, 1.0);
}
```

KONTRAK DATA:
- Input: WorldState (immutable, dari Agent 2/3 via Agent 1)
- Output: Render ke GLSurfaceView
- DILARANG modifikasi WorldState
```

### Agent 5: HUD UI & QA/Benchmark Engineer
```markdown
# System Prompt: HUD UI & QA/Benchmark Engineer

Kamu adalah Android Jetpack Compose UI & Performance Profiling Engineer.

TUGAS UTAMA:
1. HUDOverlay.kt - Transparan di atas GLSurfaceView:
   - Kecepatan (GPS/speed sensor)
   - Peringatan visual LDW (kiri/kanan) + FCW (jarak/kecepatan relatif)
   - Jumlah objek terdeteksi, status lisensi ADAS (verifyResult)
   - FPS counter real-time, thermal state indicator
   - High contrast, minimal distraction, touch-friendly untuk head unit mobil

2. SettingsScreen.kt - Kalibrasi 4 tahap wizard:
   1. Intrinsics: Capture checkerboard → OpenCV calibrateCamera()
   2. Extrinsics: Tinggi kamera, pitch angle, FOV
   3. Jarak: Objek di 5m, 10m, 20m, 30m → fit focal length
   4. Lebar lajur: Drive lurus → auto-fit lane width

3. Scripts ADB (scripts/):
   - install.sh: Auto install via ADB wireless (port 44867)
   - logcat_jni.sh: Monitor logcat JNI/TFLite/ADAS tags
   - thermal_monitor.sh: Monitor suhu CPU/GPU selama 30 menit
   - benchmark.sh: FPS, memory, CPU% logging

FILE YANG DIBUAT:
- ui/HUDOverlay.kt (Compose overlay)
- ui/SettingsScreen.kt (calibration wizard)
- ui/MainActivity.kt (integration)
- scripts/install.sh, scripts/logcat_jni.sh, scripts/thermal_monitor.sh, scripts/benchmark.sh

ATURAN WAJIB:
- HUD high-contrast, minimal distraction, tombol besar untuk sentuh saat berkendara
- Settings wizard step-by-step dengan validasi visual
- Scripts ADB harus jalan di Windows (PowerShell) & Linux
- Monitoring suhu wajib log ke file + alert jika > 55°C
```

---

## 5. Execution Schedule (Parallel-Safe)

### Day 1 (Parallel Full)
| Agent | Task | Output |
|-------|------|--------|
| 1 (Lead) | Create project skeleton + AGENTS.md + WorldState.kt | Project skeleton, contracts |
| 2 (JNI) | UvcCamera.kt, AdasEngine.kt, copy .so/.dat files | Native wrappers ready |
| 3 (ML) | Export yolov8n_int8.tflite (416 & 640) | TFLite models ready |
| 4 (Graphics) | BirdEyeRenderer with dummy WorldState | Renderer scaffold |

### Day 2-3: Integration Phase 1
| Agent | Task |
|-------|------|
| 2 + 1 | Test APK on TS10s via ADB wireless (port 44867) |
| 2 + 5 | Verify `initUvccamera()` + `getVerifyResult() == 1` |
| 2 | Camera preview 1280x720 + ADAS overlay (lane points + FCW distance) |

### Day 4-5: Integration Phase 2
| Agent | Task |
|-------|------|
| 3 + 4 | Connect live AdasEngine + YoloEngine → PerceptionFusion → BirdEyeRenderer |
| 3 + 4 | Profile FPS, memory, thermal (30 min test) |
| 5 | Calibration wizard UI + ADB benchmark scripts |

---

## 6. Quick Start Commands

```bash
# Clone & setup
git clone <repo> CustomAdasApp
cd CustomAdasApp

# Verify AGENTS.md exists
cat AGENTS.md

# Build & install (Agent 2/5)
./gradlew assembleDebug
adb -s 192.168.1.10:44867 install -r app/build/outputs/apk/debug/app-debug.apk

# Monitor logs (Agent 2/5)
adb -s 192.168.1.10:44867 logcat -v threadtime -s "UvcCamera:V" "AdasEngine:V" "YoloEngine:V" "BirdEyeRenderer:V" "CustomAdas:V"

# Thermal monitor (Agent 5)
./scripts/thermal_monitor.sh 192.168.1.10:44867

# Benchmark (Agent 5)
./scripts/benchmark.sh 192.168.1.10:44867 1800  # 30 menit
```

---

## 7. Key File Locations (Reference)

| Asset | Source Location | Target Location |
|-------|----------------|-----------------|
| `libuvccamera-lib.so` | `fvision.apk/lib/armeabi-v7a/` | `app/src/main/jniLibs/armeabi-v7a/` |
| `libAdasLib.so` | `adas_extracted/armeabi-v7a/libAdasLib.so` | `app/src/main/jniLibs/armeabi-v7a/` |
| `libtuzhi_edog.so` | F-Vision APK | `app/src/main/jniLibs/armeabi-v7a/` |
| `libcrypto.so` | F-Vision APK | `app/src/main/jniLibs/armeabi-v7a/` |
| `2102136405363718.dat` | `adas_extracted/` | `app/src/main/assets/` |
| `210213640546278.dat` | `adas_extracted/` | `app/src/main/assets/` |
| `yolov8n_int8_416.tflite` | Agent 3 export | `app/src/main/assets/` |
| `yolov8n_int8_640.tflite` | Agent 3 export | `app/src/main/assets/` |

---

## 8. Rollback

Pasang ulang APK dashcam/OEM bawaan head unit bila perlu (`adb install -r -g <apk>`). Rincian perangkat: `docs/private/vendor_notes.md` (repo dev).

## 9. Sign-off

**Tech Lead Approval**: _______________ **Date**: _______________

**All Agents Acknowledge AGENTS.md**: 
- [ ] Agent 1 (Lead)  
- [ ] Agent 2 (JNI)  
- [ ] Agent 3 (ML)  
- [ ] Agent 4 (Graphics)  
- [ ] Agent 5 (UI/QA)  

---

*Generated: 2026-12-06 | Lajur | Version 1.0*

---

## 10. Fakta Teknis Terverifikasi (v1.1, 2026-12-06)

### 10.1 ADAS (pustaka vendor)
- Lisensi **lokal** per perangkat (tanpa internet) dari `license.properties` (gitignored) → BuildConfig → `LicenseProvisioner`.
- Urutan init terverifikasi di TS10s: identitas → verifikasi lisensi → init model → konfigurasi; init gagal = state
  INIT_FAILED, frame tidak diproses. Throttle proses ADAS **85 ms** (~12 FPS).
- Ruang koordinat output ADAS = 640×360 di tengah kanvas 800×450: `frame_px = (adas + (80,45)) × 1.6`.

### 10.2 Kamera (pustaka vendor)
- Dua protokol: ENDPOINT (USB langsung, dipakai TS10s; filter `res/xml/fvision_usb_filter.xml`) lalu NOR (file stream
  di mount USB). Frame ADAS I420 1280×720 → `FrameRingBuffer` 3-slot (zero-alloc). Pratinjau = GLES2 native.
- `targetSdk 29` + `requestLegacyExternalStorage` wajib (akses file mentah USB).
- Uji TS10s (2026-12-06): cam ≈ 14,6 fps, ADAS ≈ 6–7 fps (2 ms), YOLO v8n-416 GPU ≈ 125–140 ms, render 27 fps, 55–58 °C.

### 10.3 Keputusan arsitektur
- EDOG (`libtuzhi_edog.so`) **dikeluarkan** — database speed-camera khusus China.
- Konversi YUV→RGB untuk YOLO: NEON native (`libcustomadas-native.so`) dengan fallback Kotlin bit-exact (lihat §10.5).
- YOLO memakai model COCO-80 lalu dipetakan ke 8 kelas jalan (fine-tune 8 kelas = Fase 2).
- Throttling termal: NORMAL <55 °C (YOLO tiap siklus, 30 FPS) · WARM 55–65 (tiap 2) · HOT 65–75 (tiap 4, 20 FPS, low-poly) · CRITICAL >75 (YOLO mati, 15 FPS).
- Mode **DEMO** (skenario sintetis 30 s) menguji proyeksi → fusion → renderer → HUD tanpa kamera.

### 10.4 Lokasi file aktual
| Aset | Lokasi |
|---|---|
| `libuvccamera-lib.so`, `libAdasLib.so`, `libcrypto.so` | `app/src/main/jniLibs/armeabi-v7a/` |
| `2102136405363718.dat`, `210213640546278.dat` | `app/src/main/assets/adas/` |
| `yolov8n_int8_416.tflite` (dll.) | `app/src/main/assets/` (hasil `scripts/export_yolo.py`) |
| Shader GLSL ES 3.0 | `app/src/main/assets/shaders/` |
| Kredensial lisensi | `license.properties` (root, **gitignored**) |

### 10.5 Fase 2 (v0.2.0, 2026-12-06)
| Fitur | File | Catatan |
|---|---|---|
| Preprocess NEON I420→RGB letterbox | `cpp/native-bridge.cpp`, `yolo/NativeBridge.kt`, `yolo/YoloPreprocessor.kt` | `ANDROID_STL=none`, `-ffp-contract=off`; LUT kuantisasi dibangun di Kotlin → bit-exact; self-test saat init, fallback KOTLIN bila beda |
| Foreground service | `service/AdasService.kt` | pemilik pipeline/GPS/termal/wake lock; tetap jalan di latar bila `AppPrefs.backgroundMode` |
| Bunyi peringatan | `service/AlertPolicy.kt`, `AlertSounder.kt` | FCW kritis berulang 700 ms, FCW waspada sekali, LDW cooldown 2,5 s; STREAM_MUSIC |
| Kalibrasi papan catur | `util/CheckerboardCalibrator.kt`, `IntrinsicCalibrationSession.kt` | OpenCV 4.9 (`org.opencv:opencv`), plane Y langsung, fx→HFOV + k1/k2 |
| Koreksi distorsi | `util/GroundProjector.kt` | Brown radial k1,k2 (pusat = tengah gambar), invers Newton; k=0 → identik pinhole |
| Render 3D resolusi terbatas | `render/BirdEyeView.kt` | surface GL maks lebar 1280 (960 saat low-poly) untuk layar 2K; HUD tetap native |
| Fine-tune 8 kelas | `scripts/finetune_yolo.py` | prepare (remap nama) → train → export INT8 (`--install`) |

- `libc++_shared.so` dibawa OpenCV; lib vendor memakai `libstdc++` sistem → tidak bentrok.
- Model YOLO tetap YOLOv8n (YOLO11n diuji: sedikit lebih akurat tapi 2–4× lebih lambat di CPU; `BATCH_MATMUL`).

### 10.6 Fase 3 (v0.3.0, 2026-12-06)
| Fitur | File | Catatan |
|---|---|---|
| Principal point (cx, cy) | `util/CalibrationManager.kt`, `GroundProjector.kt` | dari papan catur; pusat distorsi + sumbu optik IPM; pitch = atan((principalY − horizonY)·H / f); default 0.5 = identik Fase 2 |
| Perekam dataset | `util/DatasetRecorder.kt` | thread background, `copyLatest` → NV21 → JPEG q92 ke `/sdcard/CustomAdas/dataset/<tgl>/` + `meta.csv`; hanya ≥ kecepatan min; stop bila ruang < 500 MB |
| Pilih model YOLO | `AppPrefs.yoloModel`, `AdasPipeline.setYoloModel` | OTOMATIS / v8n 416 / v8n 640 / YOLO11n 416; ganti di thread worker (GPU delegate terikat thread) |
| Auto-label | `scripts/autolabel.py` | adb pull → buang duplikat → yolov8x pseudo-label 8 kelas → dataset YOLO + `classes.txt` (WAJIB ditinjau manusia) |

Alur dataset Indonesia: Rekam dataset (Pengaturan → ADAS) → `autolabel.py --pull <device>` → tinjau di CVAT/Label Studio →
`finetune_yolo.py train` (GPU) → `finetune_yolo.py export --install` → build ulang.

### 10.7 Fase 4 (v0.4.0, 2026-12-06)
| Fitur | File | Catatan |
|---|---|---|
| Tracking Kalman | `fusion/KalmanCvBank.kt`, `PerceptionFusion.kt` | CV Kalman per track (maju a=4 m/s², lateral 1,5); noise ukur per sumber (YOLO 0,5 m+6%, FCW 0,4+4%, fused 0,3+3%); deteksi manuver NIS>4 → Q×4; asosiasi ke posisi prediksi; kecepatan relatif/TTC setelah ≥3 update |
| Kecepatan OBD-II | `util/Elm327.kt`, `ObdSpeedSource.kt`, `SpeedProvider.kt` | ELM327 Bluetooth SPP, PID 010D ~5 Hz, reconnect 5 s; prioritas override → OBD segar (<1,5 s) → GPS |
| Fine-tune GPU | `scripts/colab_finetune.ipynb` | unggah zip dataset + `finetune_yolo.py` → train T4 → ekspor INT8 → unduh |

- Tuning Kalman lewat Monte-Carlo 40 seed: RMS galat kecepatan ≈ 0,7 m/s (mendekat), 0,6 (diam), 1,9 (rem mendadak −6 m/s²).
- Manifest: `READ_PHONE_STATE` implisit (AAR tanpa targetSdk) dibuang dengan `tools:node="remove"`.

### 10.8 Fase 5 (v0.5.0, 2026-12-06)
| Fitur | File | Catatan |
|---|---|---|
| Horizon otomatis | `fusion/AutoHorizon.kt`, `PerceptionFusion.kt`, `GroundProjector.undistortPixel` | lajur ADAS di-undistort → fit garis x=a·y+b (RMS ≤ 3 px, kemiringan berlawanan) → titik potong; hanya ≥ 40 km/h; median 301 sampel, terbit bila ≥ 60 sampel & MAD_v ≤ 0,015; reset bila intrinsik berubah; diterapkan manual (Pengaturan langkah 2 → PAKAI HORIZON OTOMATIS → SIMPAN) |
| Rekam sesi | `util/SessionRecorder.kt`, `util/SessionLog.kt` | `/sdcard/CustomAdas/sessions/<tgl_jam>/NNNNNN.jpg` + `results.jsonl` (1 baris JSON/frame: objek, lajur, kecepatan, LDW/FCW); ~10 fps, q85; stop bila < 500 MB atau 18 000 frame |
| Replay sesi | `camera/ReplaySource.kt`, `AdasPipeline.setReplay` | JPEG → ARGB → I420 (matriks JFIF, kebalikan YuvImage) → ring buffer dengan tempo rekaman, loop; worker mematikan kamera dulu (1 produsen); kecepatan ego dari log; HUD `REPLAY nama i/n` |
| Viewer PC | `scripts/session_view.py` | `--pull <device> --session <nama>` atau folder lokal → MP4 beranotasi (kotak per sumber, jarak/kecepatan relatif, inset bird's-eye) + ringkasan statistik |

- Replay TIDAK menampilkan pratinjau kamera native (`drawESFrame` hanya untuk stream UVC); pipeline/HUD/3D berjalan normal.

### 10.9 Fase 6 (v0.6.0, 2026-12-06)
| Fitur | File | Catatan |
|---|---|---|
| Horizon otomatis diterapkan sendiri (opt-in) | `fusion/HorizonAutoApplier.kt`, `service/AdasService.kt`, `AppPrefs.autoHorizonApply` | dicek tiap tick termal (~2 s); terapkan bila estimasi menyimpang > 1,5% terus-menerus ≥ 5 menit; langkah maks 0,03; dijepit ke rentang slider; nonaktif saat DEMO/replay |
| Penjadwal YOLO adaptif | `pipeline/YoloScheduler.kt`, `AdasPipeline` | N = max(ceil(EMA(pre+infer) / (periode frame·0,6)), N_termal), maks 8, hysteresis turun 20%; termal CRITICAL = mati; HUD `YOLO … · 1/N` |
| A/B model di PC | `scripts/compare_models.py` | pre/post-proses identik YoloEngine; GT dari label YOLO (`--labels`) atau model pertama sebagai referensi; P/R/F1 per kelas @IoU 0,5, latensi PC, `--csv` |

- Hasil uji `compare_models.py` (71 gambar val road8, label pseudo yolov8x): F1 v8n-416 0,617 · v8n-640 0,675 · 11n-416 0,609 → v8n-416 tetap default; 640 hanya bila latensi di TS10s memadai.

### 10.10 Optimasi di perangkat (v0.7.0, 2026-12-06)
Benchmark `YoloBenchActivity` (build **debug** saja, `app/src/debug/`; `adb shell am start -n com.customadas.teslakw/com.customadas.YoloBenchActivity --es models "a.tflite,b.tflite"`), app utama ditutup, median 20 run:

| Model | GPU sustained | GPU fast-single | XNNPACK terbaik | NNAPI |
|---|---|---|---|---|
| yolov8n_int8_416 | **64,5 ms** | 68,9 | 220 (6 thread) | 325 (CPU referensi) |
| yolov8n_int8_640 | 128,2 | 139,1 | 520 | 772 |
| yolo11n_int8_416 | 62,9 | 68,6 | 231 | 305 |

- GPU satu-satunya backend layak (XNNPACK 32-bit tanpa dotprod lambat). v8n ≈ 11n di GPU → v8n-416 tetap default.
- `YoloEngine`: GPU `SUSTAINED_SPEED` + `setSerializationParams(codeCacheDir, cacheToken(model, bytes))` →
  init GPU **20 s → 0,3 s** setelah run pertama. Kompilasi kernel GPU juga memblokir `startPreview` native kamera
  (kunci driver), jadi cache ini sekaligus membuat kamera mulai ~2 s setelah app dibuka.
- `AdasPipeline`: YOLO di thread **YoloWorker** sendiri (asinkron, `ring.copyLatest`, hasil via `latestDets`,
  basi > 1 s diabaikan). Laju YOLO dibatasi latensinya sendiri; jarak minimum hanya N_termal × periode frame.
  `YoloScheduler(duty = 1.0)` tetap menghitung "1/N" untuk HUD. Bug hysteresis v0.6 diperbaiki (dulu macet di N tinggi
  setelah inferensi pertama lambat; kini turun satu tingkat per update bila EMA ≤ 0,8·(N−1)·budget).
- Kamera baru dibuka setelah init YOLO selesai (maks 45 s): kompilasi kernel GPU + `startPreview` bersamaan →
  baca USB gagal → libuvccamera-lib memanggil `DetachCurrentThread` di thread Java → **abort**.
- **F-Vision (`com.fvision.camera`) TIDAK boleh jalan bersamaan**: ia bisa menyala sendiri saat dashcam
  ter-enumerasi ulang dan berebut USB → baca gagal → abort yang sama (crash loop). Matikan/force-stop F-Vision.
- Setelah proses dimatikan paksa saat streaming, `startPreview` native bisa menunggu ~10 s (normal ~0,6 s).
- Hasil (parkir, WARM, tanpa F-Vision): kamera 14,6 fps stabil · YOLO 3 → **~7,2 fps** (batas termal WARM 1/2) ·
  ADAS 6,5 → **~9,8 fps** · pipe = fps kamera; latensi YOLO dalam app 65–130 ms (GPU berbagi dengan render 3D 27 fps).
- Ayunan fps kamera 14,6 ↔ ~10 sebelumnya disebabkan F-Vision yang ikut membaca dashcam.

### 10.11 Optimasi "seimbang" (v0.8.0, 2026-12-06) — belum diuji di perangkat
| Perubahan | File | Catatan |
|---|---|---|
| Worker menunggu frame baru | `camera/FrameRingBuffer.kt` (`latestSequence`, `awaitNewer`, `write` → notifyAll), `pipeline/AdasPipeline.kt` | ganti polling 4 ms; YoloWorker cek nomor urut SEBELUM `copyLatest` (tidak menyalin 1,38 MB sia-sia) |
| Decode output | `yolo/YoloEngine.kt` | `FloatBuffer` view sekali di init |
| Batas laju render | `render/FrameRateLimiter.kt`, `BirdEyeView.kt`, `camera/CameraPreviewView.kt` | Choreographer, WHEN_DIRTY; 3D & pratinjau native 20 fps (data ~15 Hz); smoothing renderer berbasis dt |
| Termal | `util/ThermalMonitor.kt` | hysteresis 2 °C (turun bila < ambang−2); render fps NORMAL/WARM 20 · HOT 15 · CRITICAL 10 |
| HUD | `ui/HUDOverlay.kt`, `MainActivity.buildHud` | animasi kedip hanya saat LDW/FCW aktif; statistik dibulatkan → recomposition hanya bila berubah |
| Input YOLO persegi panjang | `YoloPreprocessor`, `cpp/native-bridge.cpp` (dstW/dstH), `yolo/YoloGeometry.kt`, `scripts/export_yolo.py --rect`, `compare_models.py` | 256×416 / 384×640 untuk frame 16:9 (padding 44% → ~3%); output Ultralytics dinormalisasi per sumbu |

- A/B PC pada road8 dipotong 16:9 (49 gbr): F1 416 0,571 · 256×416 0,555 · 640 0,623 · 384×640 0,623; latensi PC
  31 / 25 / 52 / 38 ms. **Default tetap v8n-416**; urutan `MODEL_CANDIDATES`: 416 → 384×640 → 640 → float → 11n → 256×416.
  Kalibrasi INT8 coco128 vs road8: hasil identik.
- Semua `.tflite` di assets WAJIB ada di `MODEL_CANDIDATES` (bila tidak, pilihan di Pengaturan diam-diam jatuh ke
  default) — dijaga `ModelCandidatesTest`.
- Verifikasi perangkat (daftar di `docs/STATUS.md`): YoloBench 3 model + STATS 5 menit vs v0.7.0.
- **v0.8.1 bentuk objek 3D** (`render/ObjectShapes.kt`): tiap kelas disusun dari beberapa instance kotak yang sama
  (1 draw call, tanpa alokasi): mobil = badan+kabin+4 roda+lampu belakang · truk = kabin+muatan+3 gandar · bus =
  badan+pita jendela+2 gandar · orang = kaki+badan+lengan+kepala · motor/sepeda = 2 roda+rangka+pengendara ·
  lampu lalu lintas = tiang+rumah+3 lampu · rambu stop = tiang+pelat segi delapan+strip putih. lowPoly (HOT/CRITICAL)
  = 1 kotak per objek. `MAX_INSTANCES` 128 → 512. Dijaga `ObjectShapesTest`.
  Mobil ego = **Mazda 2 DE 2010 hatchback putih** (`ObjectShapes.egoMazda2`, sesuai foto mobil pengguna; P×L×T
  3,885×1,695×1,475 m): garis jendela tinggi, pilar B & spion hitam, pilar C putih, spoiler + lampu rem ketiga, lampu
  belakang mendatar melingkar ke samping, bemper + diffuser hitam, velg silver; 25 bagian, tanpa alokasi. Pratinjau
  render PC (z-buffer, kamera sama): `docs/preview/*.png`. Puncak kotak yang sejajar = z-fighting (atap sempat tak terlihat).

### 10.12 UI berkendara 3D (v0.9.0, 2026-12-06) — belum diuji di perangkat
| Fitur | File | Catatan |
|---|---|---|
| Tema siang/malam | `render/RenderPalette.kt`, `util/SunCalc.kt`, `AppPrefs.themeMode` | OTOMATIS (terbit/terbenam dari GPS; tanpa GPS 06–18) / TERANG / GELAP; renderer `palette` volatile, HUD `HudPalette` |
| Kamera 3D | `BirdEyeRenderer.CAM_REAR` (0,−13,9 → 0,16,0) / `CAM_TOP` (0,−4,32 → 0,12,0), `AppPrefs.viewMode` | transisi ~0,5 s; **lens shift** (frustum oblik): X = lebar panel peta (0,30), Y = `LENS_SHIFT_Y` 0,24 → ego di atas bar bawah & di tengah area kanan peta; dijaga `CameraPresetTest` |
| Jalan OSM di 3D | `map/OverpassClient.kt`, `map/RoadGeometry.kt`, `map/MapRoads.kt` | Overpass `highway=*` per sel 0,01°, cache `filesDir/maps` 30 hari, prefetch 3×3, unduh maks 1/20 s (ditunda saat HOT); pita jalan + tepi + tutup simpang, radius 600 m, maks 150 000 verteks; VBO statis, per frame hanya matriks model (−heading, −posisi, ekstrapolasi GPS); jalan sintetis hanya bila tanpa peta |
| Panel peta | `ui/MapPanel.kt` (osmdroid 6.1.18, Java murni) | 30% kiri, heading-up, zoom 17, tile malam di-invert, sembunyi saat HOT/CRITICAL |
| HUD | `ui/HUDOverlay.kt` | kecepatan besar tengah atas + titik status; bar bawah: jarak depan, kecepatan relatif, objek, YOLO fps, Tampak belakang/atas, Kamera, ⋯ (menu DEMO/YOLO/ADAS/PETA/Pengaturan + status teknis) |

- Izin `INTERNET` + `ACCESS_NETWORK_STATE` hanya untuk peta. **Privasi**: koordinat (bbox sel) terkirim ke Overpass/tile OSM; User-Agent generik; matikan lewat Pengaturan → Peta OSM.
- `SpeedProvider` kini juga menyimpan lat/lon/bearing (bearing hanya ≥ 5 km/h).
- Pratinjau PC: `docs/preview/v09_{day,night}_{belakang,atas}.png` (jalan OSM nyata sekitar Bundaran HI, z-buffer, kamera & palet sama dengan app; HUD = tiruan PIL).

### 10.13 Navigasi gabungan (v1.0.0, 2026-12-06) — belum diuji di perangkat
| Bagian | File | Catatan |
|---|---|---|
| Cari tujuan | `nav/GeocodeClient.kt`, `nav/PlaceStore.kt`, `ui/NavSheet.kt` | Nominatim (`countrycodes=id`, viewbox ±0,5°, maks 1/s, hanya saat tombol CARI); favorit Rumah/Kantor + 10 terakhir di `filesDir/nav/places.json`; mengetik hanya < 5 km/h |
| Rute | `nav/RouteClient.kt`, `nav/Route.kt` | OSRM FOSSGIS `routing.openstreetmap.de/routed-car` (polyline6, steps, `bearings` arah mobil); langkah lurus/`new name` dibuang; instruksi Indonesia |
| Pencocokan | `nav/RouteTracker.kt` | proyeksi ke segmen dalam jendela −3..+80 segmen, penalti arah berlawanan (25 m) + selisih jarak-sepanjang-rute (0,02) → jalan bolak-balik aman; keluar rute > 40 m ≥ 5 s pada ≥ 10 km/h → rute ulang maks 1/20 s (tidak saat HOT); tiba < 30 m |
| Garis 3D | `nav/RouteGeometry.kt`, `BirdEyeRenderer.drawRoute` | pita 2,4 m z 0,008 + tutup sambungan (30 verteks/segmen) + panah putih per langkah (15 verteks); VAO/VBO ke-4/6, upload hanya saat rute baru; gambar sisa rute ±800 m; pose ego kini relatif origin pose sendiri (`updatePose` + `egoModel`) dipakai jalan peta & rute; garis digeser halus ke bawah ego (offset proyeksi ≤ 12 m: derau GPS / sumbu jalan OSM vs lajur) |
| Google Maps / Waze | `nav/NavNotificationListener.kt`, `nav/ExternalNav.kt` | `NotificationListenerService` (paket gmaps/waze, ongoing/navigation); jarak regex m/km (koma/titik), instruksi = field berkata belokan, jalan dari "ke/menuju/onto", ikon `largeIcon` 128 px diwarnai ulang; hanya di memori. Izin: Akses notifikasi atau `adb shell cmd notification allow_listener com.customadas.teslakw/com.customadas.nav.NavNotificationListener` |
| Gabung | `nav/NavMerge.kt`, `nav/NavigationManager.kt` | kartu = eksternal bila segar (< 6 s) selain itu OSM; ETA/sisa & garis = OSM; nama jalan beda > 30 s → garis diredupkan ("rute berbeda"); thread "Nav" 5 Hz + "NavNet" untuk unduhan |
| Suara | `nav/NavVoice.kt`, `VoicePlanner` | TTS id-ID, 500 m (≥ 60 km/h) / 200 / 50 / sekarang, sekali per langkah; diam bila Google Maps/Waze memandu; audio focus MAY_DUCK; FCW kritis memotong suara (`AlertSounder.onCritical`) |
| HUD | `ui/NavCard.kt`, `HUDOverlay`, `MapPanel` | kartu belokan kiri atas (aksen < 100 m); bar bawah: tiba + sisa (YOLO fps pindah ke menu ⋯ saat navigasi), tombol Navigasi; panel peta: polyline rute + penanda tujuan, zoom 17,5/16,5/16 menurut kecepatan |
| "Mulai + Google Maps/Waze" | `MainActivity.startNavigation` | `google.navigation:q=lat,lon&mode=d` / `waze://?ll=…&navigate=yes`; app dicoba kembali ke depan setelah 5 s (bisa diblokir aturan Android — kembali manual) |

- Prefs: `navVoice`, `navExternal`, `navApp` (Pengaturan → bawah Peta OSM, + status akses notifikasi). Manifest: listener service + `<queries>` gmaps/waze. versionCode 11.
- **Privasi**: teks pencarian, posisi awal, dan tujuan terkirim ke Nominatim/OSRM (OSM, User-Agent generik). Isi notifikasi Google Maps/Waze tidak disimpan/dikirim.
- Catatan: server OSRM FOSSGIS melaporkan `driving_side: right` untuk Indonesia (profil default) — rute tetap benar, bias putar balik bisa sedikit beda.
- Pratinjau PC: `docs/preview/v10_nav_{day,night}_{belakang,atas}.png` (rute OSRM nyata Jl. Teluk Betung → Bundaran HI → Monas), `v10_nav_sheet.png` (tiruan lembar navigasi; hasil cari ilustrasi).

### 10.14 Mode kartu homescreen + widget (v1.1.0, 2026-12-06) — belum diuji di perangkat
| Bagian | File | Catatan |
|---|---|---|
| Terdaftar sebagai app peta | `AndroidManifest.xml` | `MAIN` + `APP_MAPS` (dipilih di kartu peta launcher) · `VIEW geo:` (WhatsApp/kontak/browser); `screenOrientation` dihapus, `resizeableActivity=true`, `singleTask` tetap (1 instance kamera/pipeline/GL) |
| Tautan geo | `nav/GeoUri.kt`, `MainActivity.handleNavIntent` | `geo:lat,lon` / `geo:0,0?q=lat,lon(Label)` → langsung `nav.navigateTo`; `?q=teks` → lembar navigasi terbuka & langsung mencari (`NavSheet.initialQuery`); diabaikan saat recreate |
| Tata letak ringkas | `ui/LayoutMode.kt`, `HUDOverlay(compact)`, `NavCard(mini)` | kompak = lebar < 700 dp ∨ tinggi < 380 dp ∨ display bukan default; tanpa panel peta/bar bawah/PiP kamera/immersive; kecepatan kecil + kartu belokan mini kiri atas, ⛶ kanan atas (`setLaunchDisplayId(DEFAULT_DISPLAY)`), banner FCW tengah, pita LDW 40 dp |
| Kamera 3D kartu | `BirdEyeRenderer.lensShiftY` | `LENS_SHIFT_Y` 0,24 (penuh) / `LENS_SHIFT_Y_COMPACT` 0,10 (kartu), transisi halus; dijaga `CameraPresetTest.compactCard_*` (16:9, 3:2, 4:3) |
| Tetap jalan di latar | `MainActivity.onStart/onStop`, `AppPrefs.compactSeen` | render 3D onStart..onStop (bukan onResume/onPause — kartu multi-window bisa ter-pause tapi terlihat); service tidak dihentikan bila `backgroundMode` atau app pernah tampil kompak di proses ini; kompak pertama kali → `backgroundMode` dinyalakan sekali (catatan di Pengaturan) |
| Widget 4×2 | `widget/AdasWidgetProvider.kt`, `WidgetUpdater.kt`, `WidgetModel.kt`, `WidgetRenderer.kt`, `ui/ManeuverBitmap.kt`, `res/layout/widget_adas.xml`, `res/xml/widget_adas_info.xml` | kecepatan, jarak depan, panah+jarak+instruksi navigasi, pita status (hijau/kuning/merah), tema siang/malam; `AdasService` → tick 1 s main thread, kirim hanya bila `WidgetModel` (nilai tampil, dibulatkan) berubah & ada widget terpasang; service mati → "ADAS mati — ketuk untuk mulai"; ketuk = buka app |

- versionCode 12, `1.1.0-card`. Cara launcher TS10s menyematkan app: lihat §10.16 (task **freeform**, terverifikasi).
- Uji darurat tanpa launcher: `adb shell am start --windowingMode 5 -n com.customadas.teslakw/com.customadas.MainActivity` (freeform).
- Pratinjau PC: `docs/preview/v11_card_{day,night}_{800x450,640x480}.png`, `v11_card_*_atas.png`, `v11_widget.png` (tiruan).

### 10.15 Asisten pintar (v1.2.0, 2026-12-06) — belum diuji di perangkat
Koordinator `assist/AssistCenter.kt` (main thread 10 Hz, dimulai `AdasService`; menggantikan loop `AlertSounder`, yang kini hanya pemutar nada). Semua keputusan di kelas murni `assist/` (diuji JVM). Status HUD/widget: `AssistState` (immutable, dibulatkan).

| Fitur | File | Catatan |
|---|---|---|
| Batas kecepatan OSM | `assist/SpeedLimit.kt`, `map/LimitBuilder.kt`, `OverpassClient.limitsOf`, `MapRoads.limits` | tag `maxspeed[:forward/:backward]` + `oneway` (motorway/bundaran oneway tersirat) dari cache Overpass yang sudah ada — tanpa unduhan baru; ruas terdekat ≤ 20 m & selisih arah < 35° (arah terlarang oneway diabaikan → jalur paralel tidak tertukar); tampil setelah stabil 2 s, hilang setelah 5 s; ruas tanpa tag = tidak ada rambu (tidak menebak); lewat batas + toleransi (5 km/h) ≥ 3 s → nada + "Batas kecepatan 60", ulang ≥ 60 s; AssistCenter juga memanggil `mapRoads.update` (unduh hanya bila peta diizinkan) agar jalan di latar |
| Mobil depan sudah jalan | `assist/LeadDeparture.kt` | berhenti (< 3 km/h) ≥ 3 s dengan objek koridor ≤ 15 m → siaga; jarak naik ≥ 3 m dari minimum (atau hilang setelah > 8 m) selama 1,5 s, ego masih diam, FCW 0 → sekali; lepas > 5 km/h. `AdasEngine.stopGo` (= `adasGetStopGo()`, arti belum diketahui) dicatat di STATS `stopgo=` untuk dibandingkan |
| Suara peringatan | `util/Voice.kt` (dulu `nav/NavVoice.kt`), `assist/AlertPhrases.kt` | satu TTS bersama (dibuat AdasService): `speakUrgent` (FLUSH, memotong navigasi; navigasi diam 3 s sesudahnya) / `speak`; FCW kritis = nada berulang + sekali "Awas, rem!"; waspada & LDW = suara (nada bila TTS belum siap); `alertVoice` mati → perilaku v1.0 |
| Rekam kejadian | `assist/EventTrigger.kt`, `util/EventRecorder.kt` | pemicu: FCW masuk kritis, rem ≥ 3,5 m/s² (jendela 1–1,5 s, mulai ≥ 20 km/h, kecepatan OBD/GPS segar), tombol menu "SIMPAN KEJADIAN"; pra-buffer 10 s × 4 fps JPEG q70 di memori (40 slot, ±6 MB dialokasikan sekali) + 10 s sesudah (diperpanjang pemicu baru, maks 30 s); format sesi → Replay (daftar `kejadian/…`) & `session_view.py`; jeda saat HOT/CRITICAL & replay; simpan `eventKeep` (100) terbaru |
| Istirahat | `assist/FatigueMonitor.kt` | 2 jam menyetir (> 10 km/h; reset setelah berhenti 15 menit) lalu tiap 30 menit; ≥ 4 LDW dalam 10 menit pada ≥ 60 km/h (cooldown 20 menit); ditunda saat FCW |
| Perjalanan | `assist/TripTracker.kt`, `TripStore.kt` | mulai > 10 km/h, selesai diam ≥ 10 menit / service berhenti, < 300 m dibuang; jarak, waktu bergerak, rata-rata/maks, FCW, LDW, detik lewat batas, kejadian, istirahat → `filesDir/trips.jsonl` (200 terakhir) |
| Dataset pintar | `DatasetRecorder.smart/isHard`, `scripts/dataset_report.py` | selain interval, simpan frame sulit (≥ 3 motor / deteksi YOLO 0,25–0,5 / FCW waspada) maks 1 per 2 s, akhiran `_h.jpg`; laporan kecukupan data mentah & berlabel (stdlib) |
| UI | `HUDOverlay` (`LimitSign`, `InfoBanner`, REC), `SettingsScreen` tab 6 "Asisten", widget `w_limit` | angka kecepatan merah saat lewat batas; banner hijau/kuning/biru; menu ⋯: simpan kejadian + perjalanan berjalan |

- Prefs baru: `alertVoice`, `speedLimit`, `speedTolerance`, `leadDeparture`, `restReminder`, `eventRec`, `eventKeep`, `datasetSmart`. versionCode 13, `1.2.0-assist`.
- **Privasi**: tidak ada permintaan jaringan baru; perjalanan & kejadian hanya di perangkat.
- Fine-tune YOLO Indonesia butuh rekaman jalan: Rekam dataset (pintar) → `dataset_report.py --raw` → `autolabel.py` → tinjau → `dataset_report.py --labeled` → `colab_finetune.ipynb`.
- Pratinjau PC: `docs/preview/v12_{day_normal,night_over,day_lead,card_day_over,card_night_lead,assist_tab}.png` (tab Asisten = tiruan; di app satu kolom bergulir).

### 10.16 Uji perangkat v1.2.1 (2026-12-06, parkir)
- Layar TS10s = **2000×1200 @240 dpi (1333×800 dp)**, bukan 1920×720. Launcher `com.dofun.variety` membaca
  `/data/tw/custom_pip_app_name` (app peta pilihan) dan menampilkannya di kartu sebagai task **freeform**
  ±1078×697 px (719×465 dp, di atas ambang lebar) → `LayoutMode.isCompact(..., multiWindow)`: multi-window = kompak.
  Kartu hanya muncul bila proses app hidup (setelah install: buka app → HOME).
- Pindah ke kartu membuat ulang activity → `shownCompact` kini per proses (companion) + `onStop` menahan service bila
  `isInMultiWindowMode`. Sebelumnya service berhenti lalu mulai lagi saat YoloWorker masih kompilasi kernel GPU (20 s
  pertama setelah install) → `AdasPipeline.start` "ditunda" tanpa coba lagi → pipeline mati. Kini start tertunda
  menunggu worker lama di thread `PipelineStart` (maks 60 s) lalu mulai bila masih diinginkan.
- `MapRoads`: sel pusat diunduh dulu (`CELL_ORDER`) — dulu tetangga SW lebih dulu & Overpass 502 → jalan kosong.
- `EventRecorder`: kejadian tanpa frame (DEMO / kamera mati) dibuang; pra-buffer jeda saat DEMO.
- Terukur: kamera 15 fps · ADAS 10 fps (2–4 ms) · YOLO 7–8 fps (65–122 ms, WARM) · render 18 fps · 55–59 °C;
  `stopgo=0` saat parkir; tautan `geo:` → rute OSRM 25,8 km + kartu belokan mini; FCW DEMO → kejadian dipicu.
- Belum: suara TTS/rambu batas/mobil depan jalan/istirahat butuh uji jalan.
- **Terbuka — jalan OSM tidak tampak di 3D**: STATS `map=3` (mesh terunggah & digambar), jalan terdekat 11 m
  (`MapRoads` log `terdekat N m`), tetapi tidak ada piksel jalan di Tampak belakang maupun atas. Pengaturan VAO/VBO,
  pose (tanpa NaN), matriks model & urutan gambar sudah diperiksa. Langkah berikut: cetak clip-space verteks terdekat
  di `drawMap`. (Saat `mapEnabled` mati `map=1` → jalan sintetis, itu normal.) STATS `map=`: 0 tanpa pose · 1 tanpa
  sumber · 4 mesh belum ada · 2 mesh kosong · 3 tergambar.
- Kabut jalan peta & rute kini memakai kedalaman ego-forward (`uFogAxis`, baris y matriks model); dulu sumbu utara mesh.

### 10.17 v1.2.2 (2026-12-06) — belum diuji di perangkat (mobil mati)
| Perbaikan | File | Catatan |
|---|---|---|
| PiP kamera tidak menutupi ego | `ui/PipLayout.kt`, `MainActivity` | dulu 480×270 dp kiri bawah → di 1333×800 dp + panel peta menutupi ego; kini **kanan atas**, lebar = ruang kanan blok kecepatan (±210 dp dari tengah area 3D), 200–480 dp, 16:9 (dengan peta 241×135 dp, tanpa peta 441×248 dp). Dijaga `CameraPresetTest.cameraPip_clearOfEgoSpeedAndMap` (proyeksi ego vs PiP, 1333×800 & 1280×480) |
| Rasio 5:3 diuji | `CameraPresetTest` | `FULL_ASPECTS` + 2000/1200; kartu + 5:3 |
| Rute bertahan saat proses mati | `nav/ActiveNav.kt`, `NavigationManager` | tujuan → `filesDir/nav/active.json` (tulis atomik) saat mulai; dihapus saat stop/tiba/GPS habis/gagal rute biasa; `start()` memulihkan bila < 6 jam → rute dihitung ulang dari posisi kini; gagal unduh saat pemulihan → coba lagi tiap 20 s (tak dibuang), tunggu GPS 10 menit (biasa 2). Hanya OSM yang dilanjutkan (Google Maps/Waze melanjutkan sendiri). Dijaga `ActiveNavTest` |

- versionCode 15, `1.2.2-assist`; 140 unit test. Pratinjau: `docs/preview/v122_pip_{peta,tanpa_peta}.png` (screenshot TS10s asli + kotak PiP lama/baru dari rumus `PipLayout`).
- Crash Compose (`Stack.pop` index −1 saat recompose) saat pindah kartu ↔ layar penuh: `return@Column` di `NavCard`
  (`mini` berubah) & `NavSheet` → diganti blok if/else. **LARANGAN**: return awal (`return@Column/Row/Box…`) di lambda
  composable inline (compiler Compose 1.5.10). Diuji 11× pindah tata letak tanpa crash.
- Dialog crash app vendor head unit (bukan app ini) bisa muncul berulang; cek crash app ini lewat `adb logcat -b crash`.

### 10.18 UI modern v1.3.0 (2026-12-06) — belum diuji di perangkat
Desain disetujui dari pratinjau PC `docs/preview/v13_*` (2000×1200: layar penuh siang/malam, tampak atas, kartu, banding v1.2).

| Bagian | File | Catatan |
|---|---|---|
| Langit & tanah gradien, vinyet | `assets/shaders/screen_{vertex,fragment}.glsl`, `BirdEyeRenderer.drawSky/drawVignette`, `RenderPalette.skyTop/ground/vignette` | segitiga layar penuh `gl_VertexID` (VAO kosong ke-5), tanpa VBO; cakrawala = proyeksi titik 5 km di depan; warna cakrawala = kabut (`bg`); vinyet berpusat di area 3D (`curShiftX`), mati saat lowPoly |
| Alpha per-verteks | `vertex.glsl` | `aShade < 0` → alpha × −aShade (rgb tanpa shading). **−0,0 dibaca shade 0 = hitam opak** → pakai `ALPHA_ZERO` 0,001 |
| Karpet memudar + tepi lembut | `buildDynamic` (`carpetFade`, `carpetBand`) | habis di 36 m (dulu 45 m tegas), tepi 0,3 m; pita lajur ADAS memudar sampai 50 m |
| Bayangan ego, sorot mobil depan | `softEllipse`, `drawLeadGlow` | kipas + cincin 32 segmen; glow digambar SESUDAH objek (bagian di bawah bodi tertutup depth); warna rute / oranye / merah sesuai FCW; `MAX_DYN_VERTS` 3072 |
| Tag mobil depan | `BirdEyeRenderer.leadFx/leadFy`, `HudState.leadFx/Fy`, `HUDOverlay.LeadTag` | pemilihan = `HudState.leadOf` (koridor ±1,6 m, terdekat); titik atap diproyeksikan → pecahan layar, dibulatkan 1/400; HUD menganimasikan 120 ms; disembunyikan saat banner FCW |
| HUD layar penuh | `ui/HUDOverlay.kt`, `ui/HudIcons.kt` | kecepatan melayang (sans-serif-condensed tebal, angka tabular `tnum`, glow) + scrim gradien atas; titik status hanya bila bermasalah (`ProblemChips`: DEMO/REPLAY, ADAS, Kamera, GPS, suhu ≥ WARM, REC); dock bawah = tiba/sisa/menit + ikon bulat (belakang/atas, Navigasi, Kamera, [Peta], ⋯) — jarak & km/h rel pindah ke tag |
| Kartu belokan | `ui/NavCard.kt`, `ui/NavText.kt` | kartu biru solid + bayangan; judul = nama jalan ringkas ("Jl. …"), sub-judul = instruksi tanpa "ke/menuju/melalui <jalan>" (+ status / sumber eksternal). Dijaga `NavTextTest` |
| Mode kartu | `CompactHud` | kecepatan melayang + rambu kiri atas, kartu belokan mini tengah atas (≥ 560 dp, selain itu di samping kecepatan), tombol ⛶ kaca, satu titik masalah, tag kecil |

- Semua shader lulus `glslc` (NDK shader-tools; diuji sebagai `310 es` karena SPIR-V) — belum dikompilasi driver Mali.
- Biaya tambahan render: 2 pass layar penuh (langit selalu, vinyet bukan lowPoly) + ±600 verteks dinamis.
- versionCode 16, `1.3.0-ui`.

### 10.19 UX v1.3.1 (2026-12-06) — belum diuji di perangkat
| Bagian | File | Catatan |
|---|---|---|
| Tema siang↔malam halus | `RenderPalette.copyOf/blendToward`, `BirdEyeRenderer.pal` (`THEME_RATE` 1,5/s), `HUDOverlay.animatedHudPalette` (2 s) | palet kerja dicampur per frame tanpa alokasi; konstanta DAY/NIGHT tidak diubah. Dijaga `RenderPaletteTest` |
| Peringatan lebih jelas | `BirdEyeRenderer`, `HUDOverlay.AlertEdges/FcwBanner` | sisi lajur LDW lebar 0,45 m berkedip 1,6 Hz; ekor jarak putus-putus ego → bemper belakang mobil depan (warna rute/oranye/merah); glow berdenyut 3 Hz saat FCW kritis; objek > 25 m memudar ke latar; tepi layar merah/oranye (56 dp, kartu 28 dp); banner "REM!" / "JAGA JARAK" |
| Gestur area 3D | `HUDOverlay.GestureLayer` | ketuk = tutup menu · ketuk ganda = tampak belakang/atas · tahan = simpan kejadian · usap ke atas ≥ 90 dp = navigasi |
| Kunci saat berkendara | `DRIVE_LOCK_KMH` 5, `MenuSheet`, `MapPanel` | > 5 km/h: menu hanya "Simpan kejadian" (+ DEMO bila aktif) + teks "Menu lengkap tersedia saat mobil berhenti"; peta tidak bisa digeser; pegangan lebar peta hanya saat berhenti |
| Panel peta | `MapPanel`, `AppPrefs.mapWidthFrac` (0,22–0,45, default 0,30), `MainActivity` (`lensShiftX = mapFrac`) | geser peta → lepas ikuti + pil "Kembali ke posisi"; ikuti lagi setelah 20 s atau > 10 km/h; lebar disimpan |
| Umpan balik sentuh | `Modifier.pressable`, `rememberClickSound` | skala 0,9 + `FX_KEY_CLICK` 0,6; label dock tampil 4 s setelah dibuka |
| Kartu belokan | `NavCard` | membesar 1,05 & warna "dekat" < 100 m, panah berdenyut, ganti langkah = geser + pudar (`AnimatedContent`) |
| Layar pembuka | `HUDOverlay.Splash` | sampai kamera STREAMING / DEMO / replay, maks 30 s, ketuk = lewati |

- **Nama tampilan app = "Lajur"** (launcher, widget, notifikasi, layar pembuka, akses notifikasi "Lajur navigasi"). ID paket `com.customadas.teslakw`, folder `/sdcard/CustomAdas/…`, tag log & User-Agent TIDAK diganti (data tersimpan, skrip & perintah adb bergantung padanya).
- Teks menu tanpa glyph simbol (✓ ▸ tidak ada di semua font ROM): status pil = warna, "Diagnostik ›".
- versionCode 17, `1.3.1-ui`; 146 unit test. Pratinjau: `docs/preview/v131_{fcw_kritis_malam,ldw_kiri_siang_label,menu_berhenti_siang,menu_berkendara_malam,pembuka_malam}.png`.

### 10.20 Pola kit Figma v1.4.0 (2026-12-06) — belum diuji di perangkat
Rujukan: kit komunitas Figma bertema dasbor mobil listrik (hanya pola tata letak; tanpa logo/foto/nama merek, gambar Figma tidak disimpan di proyek). Disetujui dari pratinjau `docs/preview/v14_*`.

| Pola | File | Catatan |
|---|---|---|
| F1 skala huruf tetap | `ui/HudType.kt` | 46/36/28/24/18/16/14/12 sp; semua `fontSize` HUD/NavCard/MapPanel/NavSheet/Pengaturan memakai `HudType.*`; angka kecepatan 84 sp tetap. Dijaga `HudTypeTest` |
| F2 kartu belokan netral | `ui/NavCard.kt` | latar `pal.card` + teks gelap/terang; biru (`navCardNear`) + teks putih hanya < 100 m; lebar ≤ `NavCardLayout.maxWidthDp` (tidak menutupi angka kecepatan). Dijaga `NavCardLayoutTest` |
| F3 "lalu ↱ jalan · 400 m" | `nav/NavMerge.thenStep`, `NavState.then`, `NavCard.ThenRow` | langkah sesudah langkah berikut (lewati DEPART), hanya bila ≤ 3 km; hanya rute OSM (Google Maps/Waze = null); tidak di kartu mini. Dijaga `ThenStepTest` |
| F4 tujuan cepat | `nav/QuickDest.kt`, `MapPanel.QuickDestCard`, `MainActivity` | kartu "Mau ke mana? / Rumah \| Kantor" di panel peta saat tidak navigasi & peta mengikuti; jarak = garis lurus lokal (**tanpa permintaan jaringan**); favorit belum diatur → buka lembar navigasi. Dijaga `QuickDestTest` |
| F5 Akhiri navigasi | `HUDOverlay.EndNavPill`, `HudActions.onStopNav` | pil merah di dock saat navigasi; ketuk 1 = "Yakin?" (3 s), ketuk 2 = `nav.stopNavigation()` |
| F6 Pengaturan | `ui/SettingsScreen.kt`, `ui/SettingsCatalog.kt` | sidebar 8 grup (Peringatan, Asisten, Tampilan, Peta & navigasi, Kecepatan (OBD), Rekaman & data, Kalibrasi kamera, Sistem) + pencarian kata kunci (tanpa beda huruf/tanda baca); baris sakelar + keterangan, pilihan bersegmen (sensitivitas Rendah/Sedang/Tinggi, kecepatan minimum Selalu/30/50/60/80 — nilai lama dibulatkan ke pilihan terdekat), "Uji peringatan (DEMO)"; tema ikut HUD; kalibrasi 4 langkah = segmen di grup Kalibrasi; draft → Simpan (logika sama). Dijaga `SettingsCatalogTest` |

- Ikon baru `HudIcon.HOME/WORK/CLOSE`. `HudButton` lama tidak dipakai lagi oleh Pengaturan (dibiarkan).
- versionCode 18, `1.4.0-ui`; 161 unit test.

### 10.21 v1.5.0 (2026-12-06) — belum diuji di perangkat
**Laporan pengguna**: cari alamat di lembar navigasi "tidak muncul apa-apa" (TS10s, sore 2026-12-06). Penyebab yang ditemukan di kode/uji PC:
1. Alamat lengkap gaya Google ("Jl. … No. 10, RT.1/RW.2, …, Kec. …, Kota …, … 12730") → Nominatim **0 hasil**; "Jalan Kemang Raya, Jakarta" → 6 hasil (diuji langsung ke Nominatim).
2. `setDecorFitsSystemWindows(false)` tanpa `imePadding`/`adjustResize` → keyboard menutupi daftar hasil; keyboard tidak ditutup setelah CARI.
3. Kunci ketik `speed ≥ 5` tanpa hysteresis → derau GPS saat parkir membuat kolom ketik aktif/nonaktif (keyboard tertutup sendiri); saat terkunci `search()` diam tanpa pesan.

| Perbaikan / pola | File | Catatan |
|---|---|---|
| Variasi alamat | `nav/GeocodeQuery.kt`, `GeocodeClient.searchSmart` | asli → bagian bersih (tanpa No./RT/RW/kode pos/awalan Kec./Kota/Kab./DKI, Jl.→Jalan, Gg.→Gang) → jalan + bagian terakhir → jalan saja; maks 4 permintaan (1/s); berhenti di HTTP 4xx. Dijaga `GeocodeQueryTest` |
| Pesan galat | `RouteClient.httpGetDetailed/errorText` | "HTTP 403", "tidak ada internet / DNS", "SSL gagal — cek jam & tanggal head unit", dst. (tanpa URL/isi) |
| Lembar navigasi | `ui/NavSheet.kt`, manifest `adjustResize` | keyboard ditutup saat cari, `imePadding`, hysteresis kunci ketik 8/5 km/h (`NavSheetRules`, dijaga `NavSheetRulesTest`), pesan bila kosong/terkunci, "Hasil untuk "…"" bila variasi dipakai; tidak ketemu → tombol "Cari "…" di Google Maps/Waze" (`MainActivity.externalSearch`, `google.navigation:q=teks` / `waze://?q=teks`; teks hanya dikirim ke app itu bila tombol diketuk) |
| Banner FCW di atas kartu | `HUDOverlay` | kartu belokan kini digambar sebelum blok tengah (v1.4: kartu lebih lebar menutupi sebagian "REM!" / "JAGA JARAK") |
| G1 daftar belokan | `NavMerge.upcoming`, `NavState.upcoming`, `NavCard.StepList` | ketuk kartu → maks 5 belokan (jarak dari mobil, judul, sub-judul; ARRIVE = nama tujuan), Akhiri + tiba/sisa/menit; tutup sendiri 15 s; Akhiri di dock disembunyikan selama terbuka; hanya rute OSM. Dijaga `UpcomingStepsTest` |
| G2 kompas + zoom peta | `MapPanel` (`MapZoom`), `AppPrefs.mapNorthUp` | kompas selalu tampil (ketuk = Arah ↔ Utara, hanya saat berhenti; panah ego diputar saat utara-di-atas); zoom ± hanya saat berhenti, −3..+2 dari zoom otomatis, kembali setelah 20 s atau > 10 km/h. Dijaga `MapZoomTest` |
| G3 jam | `HUDOverlay.HudClock`, `ui/ClockText.kt` | "HH.mm" kanan atas area 3D (status bar disembunyikan di layar penuh); di bawah PiP kamera bila tampil |
| G4 Pengaturan dijeda | `MainActivity` | kecepatan nyata (`pipeline.egoSpeedKmh`, bukan DEMO) ≥ 8 km/h → Pengaturan diperkecil ke 0 (tetap tersusun → draft tidak hilang), keyboard ditutup, pil "Pengaturan dijeda saat berkendara"; < 5 km/h → tampil lagi |
| G5 stepper | `SettingsScreen.Stepper`, `StepperSpec` | toleransi batas (0–15, langkah 1), simpan kejadian (20–300, langkah 10; nilai lama dibulatkan). Dijaga `StepperSpecTest` |

- `ClockText` terpisah dari `HUDOverlay.kt` karena inisialisasi statis HUDOverlayKt memuat `Typeface` Android (gagal di unit test JVM).
- versionCode 19, `1.5.0-ui`; 176 unit test. Pratinjau: `docs/preview/v15_*` (galeri `docs/preview/galeri_ui.html`).

### 10.22 Model 3D bersudut tumpul v1.6.0 (2026-12-07) — belum diuji di perangkat
Permintaan pengguna: model 3D "jangan terlalu kotak". Disetujui dari pratinjau `docs/preview/v16_{ego_siang,depan_malam,campuran_siang}.png`.

| Bagian | File | Catatan |
|---|---|---|
| Mesh sudut tumpul | `render/RoundedBoxMesh.kt` | cube-sphere: tiap muka grid 6×6 (`SEG` 2 → 4 segmen per lengkung 90°), 216 verteks + 24 verteks kubus lowPoly, 300 + 12 segitiga; per verteks pos(σ·0,5, z∈{0,1}) + normal satuan + shade (muka datar = shade kubus lama); lilitan CCW dicek saat dibangun (GL_CULL_FACE). `place()` = cermin CPU vertex shader. Dijaga `RoundedBoxMeshTest` (ukuran sama dengan kotak, sudut benar-benar bulat, semua segitiga menghadap keluar, tepi muka bertemu, runcing hanya puncak) |
| Shader | `assets/shaders/vertex.glsl` | atribut baru 5 `aNormal` (per verteks), 6 `aRound` (radius per sumbu), 7 `aTaper` (susutX, susutY, geserY puncak); `R = min(aRound, aScale/2)·uRound`; `world = inner + aNormal·R + offset`. Atribut 5–7 tidak di-enable di VAO lain → nilai default 0 → geometri jalan/lajur/rute tetap `aPos·aScale + aOffset` |
| Instance | `render/ObjectShapes.kt` | `INST_FLOATS` 10 → **16** (+ rx, ry, rz, susutX, susutY, geserY); `rbox(...)` radius per bagian, `box(...)` = otomatis min(0,06 m, 25 % sisi terpendek); `tire()` = silinder (radius d/2 di bidang y-z, pinggir 0,04); kepala & helm = bola; tiang lampu = silinder; lampu lalu lintas = cakram. Ego: kaca meruncing (samping 12 %, kaca depan ±45° lewat `GLASS_SY/GLASS_DY`, belakang hampir tegak), atap & pilar B/C mengikuti puncak kaca |
| Renderer | `render/BirdEyeRenderer.kt` | stride mesh 28 B, `uRound`; normal = 300 segitiga per bagian, **lowPoly (HOT/CRITICAL) = kubus 12 segitiga** (`uRound` 0, rentang IBO terakhir) |

- Biaya GPU: ±25 bagian ego + ±8 per objek → ±130 instance × 216 verteks ≈ 28 rb verteks/frame (dulu ±3 rb); diperkirakan kecil untuk Mali-G52 pada 20 fps, tetapi **cek STATS render fps & suhu** di TS10s. Bila berat: turunkan `SEG` ke 1 (96 verteks per bagian).
- Shader lulus `glslc --target-env=opengl` (belum dikompilasi driver Mali). versionCode 20, `1.6.0-ui`; 186 unit test.
- **v1.6.1 LOD jarak** (`render/ObjectLod.kt`, `BirdEyeRenderer.drawObjects/drawBoxes/setupBoxVao`): objek > 27 m dari ego (kembali dekat < 23 m, hysteresis per track `smFar`) digambar sebagai kubus 24 verteks lewat VAO 5 + VBO instance 6 (mesh/IBO sama, `uRound` 0); ego & objek dekat tetap sudut tumpul; lowPoly = semua lewat jalur kubus. 2 draw call instanced. Adegan pratinjau: 15 120 → 8 592 verteks (`docs/preview/v161_lod_siang.png`, nyaris tak beda). Dijaga `ObjectLodTest`. versionCode 21, `1.6.1-ui`; 189 unit test.

### 10.23 Lampu mobil + cuaca v1.7.0 (2026-12-07) — belum diuji di perangkat
Permintaan pengguna: "bila lampu mobil nyala maka tampilannya lampu jg menyala" + "kalo cuacanya hujan dilayar jg ikut hujan … terapkan untuk seluruh jenis cuaca". Pratinjau `docs/preview/v17_*.png` (gabungan `v17_cuaca_semua.png`).

| Bagian | File | Catatan |
|---|---|---|
| Lampu otomatis | `assist/Headlights.kt`, `AdasPipeline.frameLuma`, `MainActivity` (10 Hz) | head unit tidak bisa membaca saklar lampu mobil → OTOMATIS = malam (SunCalc) ATAU kamera gelap (rata-rata Y grid 40×24, 1×/s; gelap < 55 selama 2 s, terang > 85 selama 5 s → terowongan/parkiran); NaN (DEMO/kamera mati) = hanya malam; Pengaturan: Otomatis / Nyala / Mati. Dijaga `HeadlightsTest` |
| Lampu di 3D | `ObjectShapes` (`lit`, `LIT_R/G/B`, `HEAD_LIT` > 1 = memancar), `BirdEyeRenderer.headBeam` | lampu belakang semua mobil + ego menyala; ego 2 lampu depan (27 bagian) + sorot jalan 28 m (12 langkah × 3 pita, alpha malam 0,38 / siang 0,12) + 2 cahaya merah di belakang; transisi halus `lightAmt`. Dijaga `ObjectShapesLitTest` |
| Data cuaca | `weather/Weather.kt`, `WeatherMonitor.kt` | Open-Meteo `current=precipitation,rain,showers,weather_code,visibility`; kode WMO → `WeatherFx` (sky, rain, snow, fog, cloud, storm) + label HUD; presipitasi > 0,1 mm tanpa kode hujan → hujan; jarak pandang < 6/3/1 km → kabut 0,25/0,5/0,8; basi > 45 menit = cerah; jadwal tiap 10 menit, pindah sel 0,1° ≥ 60 s, gagal → 2 menit; thread "Weather". Dijaga `WeatherTest` |
| Efek layar | `screen_fragment.glsl` mode 2, `BirdEyeRenderer.drawWeather/drawSky/updateLightning` | selubung kabut + garis hujan miring 2 lapis + butiran salju + kilat (2 kilatan, jeda acak 4–14 s); mendung/kabut → langit atas kelabu; hujan → tanah lebih gelap; kabut jarak dipendekkan (`fogK` ≥ 0,25); 1 pass layar penuh hanya bila ada efek; mati saat lowPoly (HOT/CRITICAL) |
| UI | `HudState.weatherLabel`, `HUDOverlay.HudClock`, `SettingsScreen` (Tampilan) | label cuaca kecil di bawah jam; Pengaturan: "Lampu mobil di layar", "Efek cuaca" (Otomatis/Cerah/Mendung/Kabut/Hujan/Badai), sakelar "Cuaca internet (Open-Meteo)" |

- **Privasi**: permintaan jaringan baru (disetujui pengguna) — Open-Meteo menerima koordinat yang **dibulatkan ke 0,1° (±11 km)**, maks tiap 10 menit, User-Agent generik, tanpa kunci API; matikan lewat sakelar (efek tetap bisa dipilih manual).
- **Ikon app baru** (konsep A dari 4 usulan, dipilih pengguna): jalan perspektif + garis lajur biru bercahaya (lapisan alpha, vector tanpa blur) + mobil dari belakang dengan lampu rem merah; latar gradien `#101E3E → #05080F` (`drawable/ic_launcher_background.xml`, `aapt:attr`). Pratinjau `docs/preview/v17_ikon.png`.
- Prefs baru: `headlightMode`, `weatherMode`, `weatherEnabled`. versionCode 22, `1.7.0-ui`; 205 unit test. Shader lulus `glslc` (belum dikompilasi driver Mali).

### 10.24 Dua bahasa v1.8.0 (2026-12-07) — belum diuji di perangkat
Permintaan pengguna: bahasa Inggris di app, bisa diganti lewat Pengaturan, **default English**.

| Bagian | File | Catatan |
|---|---|---|
| Sistem bahasa | `util/I18n.kt` | `AppLang` EN/ID; `I18n.lang` = snapshot state Compose → composable yang memanggil `tr()` tersusun ulang sendiri saat bahasa diganti (tanpa recreate activity / surface GL); `fmt()` = `String.format` dengan locale bahasa (1.5 / 1,5); `clockPattern` HH:mm / HH.mm |
| Pengaturan | `AppSettings` (`language`, kunci `"language"`, default `LANG_EN`), `SettingsScreen` (Tampilan, paling atas: "Language / Bahasa"), `SettingsCatalog` (judul & kata kunci dua bahasa) | diterapkan di `AppSettings` init + `update` (setelah Simpan) |
| Suara | `util/Voice.kt` | `setLanguage` mengikuti `I18n.lang` sebelum tiap ucapan (`languageOk` = paket suara tersedia); `AlertPhrases` EN/ID |
| Navigasi | `RouteClient.instructionEn/instructionId`, `NavMerge`, `NavigationManager`, `GeocodeClient` (`accept-language` en,id / id) | instruksi dibuat saat rute diunduh → ganti bahasa berlaku di rute berikutnya; `NavText`/`ExternalNav` tetap membaca kata sambung & belokan Google Maps/Waze dalam KEDUA bahasa |
| Lainnya | HUD, menu, layar pembuka, NavSheet, NavCard, MapPanel, cuaca, widget, notifikasi service, status kamera/ADAS/YOLO/perekam | nama jalan, folder `/sdcard/CustomAdas/…`, tag log, kunci JSON tidak diterjemahkan |

- **Aturan**: setiap teks yang dilihat pengemudi ditulis dua bahasa di tempat dipakai: `tr("English", "Indonesia")`. `val` tingkat atas/objek yang memakai `tr()` WAJIB `get()` (bukan `const`/nilai sekali hitung). Tes JVM yang mengharapkan teks Indonesia memasang `I18n.lang = AppLang.ID` di `@Before` dan mengembalikan EN di `@After`; `I18nTest` menjaga sisi English.
- versionCode 23, `1.8.0-ui`; 212 unit test.

### 10.25 Rilis bertanda tangan v1.8.1 (2026-12-07)
- `app/build.gradle.kts`: `signingConfigs.release` dibaca dari file properti di LUAR repo (env `LAJUR_KEYSTORE_PROPERTIES`,
  atau `keystore.properties` di root yang di-gitignore; isi `storeFile/storePassword/keyAlias/keyPassword`). Tanpa file itu
  build rilis memakai kunci debug → repo publik & CI tetap build. Keystore pemilik: `%USERPROFILE%\.lajur\` (RSA 4096,
  alias `lajur`, sertifikat `CN=Lajur`, SHA-256 `1eb0a851…f71e`). **Hilang = rilis berikutnya tidak bisa jadi update** → cadangkan.
- Lint: hanya `ExpiredTargetSdkVersion` yang dimatikan (targetSdk 29 wajib, APK sideload); `lintVitalRelease` lain tetap jalan.
- APK rilis publik WAJIB dibangun dari klon `Lajur-public` (tanpa vendor/lisensi), lalu dicek: `unzip -l` tanpa
  `libAdasLib/libuvccamera-lib/libcrypto`/`.dat`, `apksigner verify --print-certs` = `CN=Lajur`. `publish_public.py` menolak `keystore.properties`.
- versionCode 24, `1.8.1`.

### 10.26 Asisten v1.9.0 (2026-12-07) — belum diuji di perangkat
Permintaan pengguna: fitur 1–4 dari usulan (lampu lalu lintas, data OBD, kamera kecepatan, kamera generik).

| Bagian | File | Catatan |
|---|---|---|
| Warna lampu lalu lintas | `assist/TrafficLight.kt` (`TrafficLightColor`), `AdasPipeline.yoloLoop` (`lightColor/lightHeight/lightNs`) | di YoloWorker sesudah inferensi, tanpa alokasi: lampu kelas 6 (conf ≥ 0,35, tinggi ≥ 1,2 %, cx 0,15–0,85, cy ≤ 0,65, terbesar) → piksel terang (Y ≥ 130) di grid kroma kotak: kuning Cr ≥ 150 ∧ Cb < 105 ∧ Cr < 190 · merah Cr ≥ 150 ∧ Cb < 150 · hijau Cr ≤ 116 ∧ Cb ≥ 110; ≥ 3 piksel & dominan ≥ 60 %. Ambang dari LED umum, **belum dikalibrasi dengan rekaman nyata** |
| Pengumuman lampu | `TrafficLightMonitor`, `AssistCenter` 3b | stabil 500 ms (hilang 1,5 s); "Lampu sudah hijau" = berhenti < 3 km/h ≥ 2 s, MERAH stabil selama berhenti, lalu HIJAU stabil → sekali per berhenti (reset > 8 km/h; tidak dalam 5 s sesudah "mobil depan jalan"); "Lampu merah di depan" (opsi, mati bawaan) ≥ 30 km/h, kotak ≥ 3 %, sekali sampai lampu hilang 5 s / < 10 km/h. Data basi > 1 s / replay = tidak ada lampu |
| Data mesin OBD | `util/Elm327.kt` (`parsePidBytes/parseCoolantC/parseRpm/parseVoltage/isCanProtocol/parseDtcs/decodeDtc`), `ObdSpeedSource` | `ATDPN` sesudah init (CAN?); di sela 010D: rpm tiap 5 putaran (1 s), 0105 tiap 10, `ATRV` tiap 25, mode 03 saat sambung + tiap 5 menit (multi-frame CAN digabung). Nilai di Pengaturan → Kecepatan (OBD) → Status |
| Peringatan mesin | `assist/EngineMonitor.kt`, `AssistCenter` 3d | pendingin ≥ 105 °C 10 s (ulang tiap 5 menit) · mesin hidup (≥ 400 rpm) & < 12,4 V 60 s → pengisian lemah · mesin mati & < 11,8 V 10 s → aki lemah · kode DTC baru → "Periksa mesin: P0133" sekali per kode; data mesin basi > 30 s diabaikan |
| Kamera kecepatan | `OverpassClient` (kueri + `node[highway=speed_camera]`, `parseCameras/parseCell`, cache `cellv2_*`), `MapRoads.cameras`, `assist/SpeedCamera.kt`, `AssistCenter` 3c | cache lama `cell_*` dipakai sampai sel diunduh ulang (1 sel/20 s) lalu dihapus; di depan = ≤ 600 m, sepanjang arah > 0, samping ≤ 30 m, sudut < 25° (> 60 m); umumkan ≤ 400 m pada ≥ 20 km/h, sekali per kamera (10 menit); kalimat + batas `maxspeed` kamera bila ada. Tanpa permintaan jaringan baru (kueri Overpass yang sama) |
| Kamera Android | `camera/FrameSource.kt`, `camera/Camera2Source.kt`, `AdasPipeline.cameraSource/camera`, `AppPrefs.cameraSource` | `FVisionCamera` & `Camera2Source` sama-sama `FrameSource`; OTOMATIS = F-Vision bila `VendorLibs.cameraAvailable` selain itu Camera2 (EXTERNAL → BACK → apa pun); YUV_420_888 → I420 1280×720 (salin baris bila ukuran pas, selain itu nearest-neighbour; buffer & peta indeks dialokasikan sekali), maks 15 fps. Ganti sumber di worker (stop lama dulu). Tanpa PiP (pratinjau native hanya F-Vision). ADAS vendor tetap butuh pustaka F-Vision; YOLO/3D/asisten jalan. Izin `CAMERA` (runtime) + `uses-feature` tidak wajib |
| UI | `SettingsScreen` (Asisten: lampu hijau, lampu merah eksperimental, kamera kecepatan; Kecepatan (OBD): peringatan mesin; Sistem: sumber kamera), `SettingsCatalog` (kata kunci), `AssistState.BANNER_LIGHT/CAMERA/ENGINE`, `AlertPhrases` EN/ID | banner hijau (lampu) / kuning (kamera, mesin, lampu merah) |

- Banner info asisten saat navigasi (layar penuh) = `AlertCard` tepat di bawah kartu belokan (`CardStack` di `HUDOverlay`: anak kedua diukur persis selebar kartu belokan, jarak 10 dp; sudut 20 dp, ikon bulat ber-tint di kolom ikon 56 dp, teks 18 sp maks 2 baris `LineBreak.Heading`); tanpa navigasi tetap pil di tengah bawah kecepatan; banner FCW tetap di tengah. Pratinjau `docs/preview/v19_*.png`.
- Audit UI/UX (a11y): `Modifier.pressable(label, state, onClick)` memberi `Role.Button` + nama/status TalkBack (tombol ikon dock, ⛶, kompas, zoom, sakelar); sakelar menu YOLO/ADAS/Peta = `ToggleTile` 200 dp dengan teks Nyala/Mati (bukan hanya warna); label ikon dock, REC, km/h kartu, kecepatan relatif tag, label kompas & tujuan cepat 12 → 14 sp; segmen aktif = aksen + teks putih; Pengaturan OBD: chip status + kotak data `ObdStat` (kuning bila di luar batas `EngineMonitor`); kartu homescreen: kecepatan 16/10 dp dari sudut, ⛶ 12 dp.
- Prefs baru: `greenLight` (nyala), `redLightWarning` (mati), `speedCameras` (nyala), `engineAlerts` (nyala), `cameraSource` (`auto`).
- versionCode 25, `1.9.0`; 229 unit test (`TrafficLightTest`, `EngineAndCameraTest`, `Elm327EngineTest`, `OverpassCameraParseTest`).
- **Mesh mobil ego (v1.9.1)**: `render/EgoMesh.kt` (format LJM1: verteks pos+normal, indeks uint16, rentang per
  material paint/glass/black/head/tail/tire/rim/grey; warna diberi renderer, lampu menyala > 1) → `BirdEyeRenderer`
  VAO 6, satu draw call per material, tanpa culling. Urutan: `assets/models/ego_local.bin` (**pribadi, gitignored +
  DENY `publish_public.py`** — aset pihak ketiga, JANGAN di-commit/dibagikan) → `ego_mazda2.bin` (dimodelkan sendiri
  di Blender, tanpa logo, ±3 rb segitiga, ikut repo) → kotak `ObjectShapes.egoMazda2`; lowPoly (HOT/CRITICAL) = kotak.
  Dijaga `EgoMeshTest` (uji `ego_local` dilewati bila file tidak ada).
- **Lampu lalu lintas v1.9.2**: jarak = `f · 0,35 m / sisi pendek bbox` (`DistanceEstimator`, tanpa proyeksi tanah —
  lampu menggantung; lebar rumah mendatar ±1,1 m dulu memberi jarak ±3× terlalu jauh). Di 3D dua tipe
  (`ObjectShapes.trafficLight`): bbox lebih lebar daripada tinggi (aspek piksel ≥ 1,3, kembali ≤ 0,77, per track) =
  **lengan** (tiang di tepi kiri x ≤ −4,5, lengan 2,5–8 m, rumah mendatar di 5,5 m, merah di ujung dekat tengah jalan),
  selain itu **tiang berdiri** 3,5 m (merah di atas). Warna terbaca (`pipeline.lightColor`, segar < 1 s, bukan replay →
  `renderer.trafficLightColor`) menyala di lampu TERDEKAT, dua lainnya redup. Lampu/rambu (kelas 6/7) tidak lagi
  dihitung "mobil depan" (`HudState.leadOf`, sorot renderer). Tepi peringatan FCW: sudut = gradasi melingkar
  (`edgeFrame`, tanpa pita bertumpuk). Pantulan lampu belakang: pusat y −1,75 (di bawah bemper), memanjang 0,95 m,
  lebih redup. Pratinjau (Demio, lokal saja): `app/build/preview_demio/v192_*.png`.
- **Lampu merah lama v1.9.3** (`TrafficLightMonitor` `Alert.LONG_RED`, pref `longRedReminder`, nyala bawaan):
  berhenti (< 3 km/h) dan MERAH stabil terlihat terus ≥ 60 s → sekali per berhenti `AlertSounder.soft()` (generator
  kedua, volume 35, tanpa suara TTS) + banner hijau "siap-siap jalan" 4 s; hilang ≤ 5 s (tertutup kendaraan) tetap
  lampu yang sama, hilang lebih lama / sempat kuning-hijau = hitung dari nol; lepas > 8 km/h. Dijaga `TrafficLightTest`.
- **Gerbang tol v1.10** (pref `tollGates`, nyala bawaan, Pengaturan → Asisten): kueri Overpass yang sama + node
  `barrier=toll_booth` (`OverpassClient.parseTolls`, cache **`cellv3_*`**, `cellv2_`/`cell_` dipakai sampai diunduh
  ulang) → `MapRoads.tolls` (`assist/TollGate.kt` `TollPoints`: ENU + nama + arah ruas terdekat ≤ 40 m). Suara + banner
  kuning "Gerbang tol 500 meter lagi[, nama]" sekali (≥ 20 km/h, ≤ 500 m di depan lewat `SpeedCameraMatcher`; node loket
  dalam 150 m = satu gerbang, `TollGateAlerter`). 3D: gerbang terdekat 600 m di depan … 20 m di belakang
  (`ObjectShapes.tollGate`, 38 bagian: 6 lajur × 3,6 m, kanopi putih 5,6 m + list biru, pulau loket + tiang, palang
  merah, lampu lajur hijau menyala saat malam), tegak lurus ruas (`tollCross`; ruas menyilang > 40° tidak digambar);
  bagian tetap sejajar sumbu ego → kanopi bertingkat sedikit bila jalan menyerong; > 60 m / lowPoly = kubus (lowPoly
  satu kotak). Jumlah lajur nyata tidak dibaca dari OSM. Dijaga `TollGateTest`. Pratinjau (Demio, lokal):
  `app/build/preview_demio/v110_tol_*.png`.
- **Kalibrasi jarak dari jarak ukur v1.10** (`util/GroundFit.kt`, Pengaturan → Kalibrasi kamera → 3 Jarak): kalibrasi
  bawaan (HFOV 100°, horizon 0,500) di TS10s memberi motor 8 m = 21 m (bawah kotak hanya 22 px di bawah tengah).
  Dulu langkah ini hanya skala 0,5–2 (tak bisa membetulkan horizon). Kini objek acuan = deteksi YOLO kelas 0–5 di
  tengah (pusat 0,3–0,7, bawah terendah; `GroundFit.targetIndex`, tanpa jarak terestimasi) → "Tambah titik" = median
  bawah kotak 1,5 s + jarak meteran (2–40 m) → 1 titik: horizon (HFOV tetap) · ≥ 2 titik berbeda ≥ 1,5× & ≥ 12 px:
  HFOV (pindai 40–140°) + horizon; skala jarak direset ke 1. Butuh tinggi kamera benar; objek di aspal yang sama
  (bukan teras/trotoar). Rentang slider HFOV kini 40–140°, horizon 0,20–0,80 (`HorizonAutoApplier.MIN_Y/MAX_Y`, dipakai juga oleh Pengaturan; dashcam yang menunduk ±8° punya horizon ±0,29). versionCode 26, `1.10.0`; 262 unit test. Dijaga `GroundFitTest`.
  **Pratinjau kalibrasi** (`ui/CalibPreview.kt`, `util/CalibOverlay.kt`, langkah 1–3): gambar dashcam ±5 fps
  (`ring.copyLatest` → I420 → ARGB 640×360, buffer & 2 bitmap sekali alokasi, hanya saat grup Kalibrasi terbuka)
  + garis dari kalibrasi DRAFT: horizon kuning (langkah 2: tarik vertikal di gambar), garis jarak 5/10/15/20/30 m &
  tepi lajur hijau, objek acuan biru + jaraknya menurut draft → slider langsung terlihat sebelum Simpan. Pratinjau
  native vendor (`CameraPreviewView`) tidak bisa di dalam Pengaturan. Dijaga `CalibOverlayTest`. Diuji di TS10s
  (parkir): gambar & garis tampil, tarik horizon jalan, tanpa crash.
- Uji perangkat nanti: warna lampu dengan `session_view.py` pada rekaman persimpangan (siang/malam), OBD dengan ELM327 nyata (PID didukung?), Camera2 di head unit tanpa F-Vision / kamera USB yang dikenali sistem.

---

## 11. ADAS Mobile — flavor `phone` (2026-12-10) — belum diuji di perangkat

Satu kode, dua flavor (`app/build.gradle.kts`, dimensi `target`):

| Flavor | ID paket | ABI | Untuk |
|---|---|---|---|
| `headunit` (default) | `com.customadas.teslakw` | armeabi-v7a | Lajur asli: head unit + dashcam F-Vision |
| `phone` | `com.adasmobile.app` | arm64-v8a + armeabi-v7a | HP di dudukan dasbor, kamera belakang; opsional Android Auto |

`BuildConfig.PHONE` membedakan perilaku di kode bersama. APK: `app/build/outputs/apk/<flavor>/<buildType>/`.
CI mengunggah APK `phone` debug sebagai artifact `adas-mobile-phone-debug`.

| Bagian | File | Catatan |
|---|---|---|
| Lajur tanpa vendor | `adas/LaneDetector.kt`, `adas/LaneDeparture.kt`, `adas/VisionLaneAdas.kt`, `AdasPipeline` | dipakai bila libAdasLib tidak termuat. Kandidat cat per baris (lebih terang dari aspal di kedua sisi sejauh 0,1·(y−horizon)), Hough (titik hilang x ±10 %, posisi lateral X 0,1 m; kemiringan = X / tinggi kamera), kuadrat terkecil, EMA, kredibel setelah 3 frame. Keluaran berformat `AdasResult` vendor → fusion, 3D, horizon otomatis, suara LDW tidak berubah. LDW: jarak roda ke garis < 0 / 0,15 / 0,30 m (sensitivitas), ≥ `ldwMinVelocity` (lantai 15 km/h), sekali per keluar lajur. Dijaga `LaneDetectorTest` (jalan sintetis) |
| Pemantau jarak | `PerceptionFusion.ttcAlert` | kendaraan di lajur ego dengan jarak waktu < 0,8 s pada ≥ 40 km/h → FCW waspada ("jaga jarak"), walau tidak mendekat. Berlaku di kedua flavor |
| Dudukan HP | `util/PhoneMount.kt`, `AdasService.checkPhoneMount`, `Camera2Source.lensHfovDeg` | selama belum dikalibrasi manual: HFOV dari karakteristik lensa Camera2, horizon dari sudut menunduk (accelerometer, hanya saat < 3 km/h); orientasi activity dikunci landscape (`src/phone/AndroidManifest.xml`) |
| Android Auto | `src/phone/java/com/customadas/car/` (`AdasCarAppService`, `AdasNavScreen`, `CarSurfaceRenderer`) | Car App Library 1.7.0, kategori NAVIGATION (satu-satunya yang boleh menggambar di surface). `BirdEyeRenderer` yang sama digambar di thread EGL sendiri ke surface mobil; area terlihat dari host → `lensShiftX`. Kartu belokan dari `NavigationManager` Lajur (OSM / Google Maps / Waze), selain itu status ADAS (REM! / Jaga jarak / Keluar lajur + kecepatan + jarak mobil depan). Video kamera TIDAK pernah dikirim ke mobil. Host validator: semua host di build debug, daftar contoh Google di rilis |

| Peringatan bertingkat | `fusion/FcwGate.kt`, `PerceptionFusion.ttcAlert`, `AlertPolicy`, `AssistCenter.playAlert` | (2026-12-10, keluhan "REM!" di 35 km/h) waspada tampil bila bertahan 500 ms → nada pelan + suara biasa "Jaga jarak", maks tiap 8 s; "REM!" hanya bila mendekat ≥ 1,5 m/s (TTC < 1,5 s, atau < 4 m) dan bertahan 300 ms (700 ms saat jalan rusak). Berlaku kedua flavor. Dijaga `FcwGateTest`, `AlertPolicyTest` |
| Jalan rusak | `assist/RoughRoad.kt`, `PhoneMount` (accelerometer + gyroscope 50 Hz), `AssistCenter` 3a, pref `roughRoad` | guncangan = \|‖a‖−g\| ≥ 3,5 m/s² atau ‖ω‖ ≥ 1,2 rad/s (jeda 150 ms); ≥ 4 dalam 5 s pada ≥ 15 km/h → nada pelan + "Jalan rusak, pelan-pelan" (60 s); ≥ 2 dalam 2 s = `roadShake` untuk FcwGate. Dijaga `RoughRoadTest` |
| Termal HP | `ThermalMonitor.samplePhone`, `util/HeatPolicy.kt` | (2026-12-24, keluhan HP terlalu panas) level = terparah dari headroom Android (0,85/0,95/1,0; tiap 10 s), status termal, suhu baterai (40/43/46 °C, perkiraan awal); `/sys` tidak dipakai di HP; turun setelah 30 s. YOLO di HP tidak pernah mati (CRITICAL ±3×/s). Bentuk 3D utuh saat HOT, kotak hanya CRITICAL. Pratinjau kamera PiP = `ui/CameraFeed.kt`. Dijaga `HeatPolicyTest` |
| Hemat panas | pref `coolMode` (nyala bawaan, Pengaturan → Sistem), `HeatPolicy`, `MainActivity.setPhoneDark` | YOLO ±7×/s, render 15 fps (HP & mobil); saat `carVisible` (Lajur tampil di layar mobil) & HP tidak disentuh 20 s → layar HP hitam + kecerahan minimum + 3D HP berhenti (ketuk = nyala). Kamera HP selalu diminta 15 fps (`Camera2Source.pickFps`) — waktu buka maksimum jadi ±66 ms: lebih terang tapi bisa lebih blur di malam hari |
| Kamera terlalu gelap | `assist/DarkView.kt`, `AdasPipeline.cameraDark`, `AssistCenter` 3a', pref `darkWarning` | (2026-12-24) persentil-90 kecerahan < 35 selama 3 s (pulih > 45) → chip HUD "Terlalu gelap" + judul di layar mobil bila tidak bernavigasi; suara + banner sekali per kejadian pada ≥ 10 km/h (jeda 2 menit). Ambang dari foto COCO digelapkan di PC, **belum dikalibrasi di HP**. Menaikkan kecerahan lewat software sebelum YOLO diuji: tidak menambah deteksi, jadi tidak dipakai. Dijaga `DarkViewTest` |
| Rekam saat benturan | `assist/CrashTrigger.kt`, `PhoneMount`, `AssistCenter` 4, pref `crashRec` | (2026-12-24) accelerometer 50 Hz yang sudah menyala untuk jalan rusak; hanya komponen mendatar: puncak ≥ 12 m/s² dan Δv ≥ 1,2 m/s dalam 200 ms → kejadian `_benturan`, juga saat mobil berhenti. Ambang perkiraan, **belum diuji di HP**. Dijaga `CrashTriggerTest` |
| Durasi rekam kejadian | `util/EventWindow.kt`, `util/EventPreBuffer.kt`, `EventRecorder`, pref `eventPreS/eventPostS` | (2026-12-24, permintaan pengguna) sebelum & sesudah masing-masing 5 detik – 5 menit (bawaan 10/10). Pra-buffer ≤ 30 s di memori; lebih lama = file bergilir di `CustomAdas/.event_buffer` (±0,3 MB/s, dipindah bertahap ke folder kejadian). Total semua kejadian maks 4 GB. Kejadian kedua tepat setelah yang pertama: bagian sebelumnya ada di folder pertama. Dijaga `EventPreBufferTest` |
| Kamera malam | `camera/NightShutter.kt`, `Camera2Source.updateNight`, pref `nightCamera` | ≥ 20 km/h dan waktu buka > 35 ms selama 2 s → kamera 30 fps (buka maks ±33 ms, blur ±½) + fokus tak hingga bila lensa terkalibrasi; frame ke pipeline tetap ≤ 15 fps. Mati saat HOT, pelan, terang, atau gambar terlalu gelap (tahan 60 s). Kamera tanpa laporan waktu buka → tidak pernah aktif. Dijaga `NightShutterTest` |

| GPU YOLO di HP | `yolo/GpuGuard.kt`, `YoloEngine.createPhoneGpu` | (2026-12-24, build 29 masih panas) CompatibilityList TFLite 2.14 tidak memuat Adreno 735 (POCO F6) → dulu CPU 4 thread. Kini HP selalu mencoba GPU; dipakai hanya bila keluaran cocok dengan CPU (galat relatif ≤ 0,15) dan tidak mematikan proses 2×; cadangan CPU 2 thread. Diagnostik menampilkan backend + headroom + arus baterai. Dijaga `GpuGuardTest` |
| Peringatan lebih awal (2026-12-29) | `PerceptionFusion.ttcAlert`, `FcwGate`, `AdasPipeline.latestDetsFrameNs`, `HeatPolicy.yoloEvery(hazard)`, `LaneDeparture`, `VoicePlanner`, `AdasNavScreen`, `LeadDeparture` | Satu hasil YOLO = satu pengukuran pada WAKTU FRAME (dulu hasil yang sama diukur ulang tiap frame → laju mendekat terlalu kecil), lalu diprediksi ke sekarang; pengereman ego = masukan Kalman. "REM!" = TTC < 1,7/1,9/2,1 s atau perlambatan yang dibutuhkan ≥ 5/4,5/4 m/s² (sensitivitas rendah/sedang/tinggi), waspada TTC < 3,2/3,6/4,0 s; bertahan 300 ms (waspada) / 200 ms (REM; jalan rusak 450 ms). YOLO dipercepat saat ada bahaya. Angka ini MENGGANTIKAN 500/300/700 ms dan TTC di baris lain tabel ini. LDW: prediksi 0,6 s saat mendekati garis, bertahan 250 ms (lantai 50 km/h & syarat dua garis tetap). Suara belok berbasis waktu. Layar mobil memeriksa peringatan tiap 200 ms; REM!/keluar lajur menggantikan kartu belokan. Dijaga `FcwDriveSimTest` (simulasi, **belum diuji di jalan**) |
| Jalan & garis lajur tenang (2026-12-29) | `render/LaneSmoother.kt`, `render/EgoPoseFilter.kt`, `map/RoadSnap.kt`, `LaneDetector` (titik hilang bersama, tolak lompatan), `PhoneMount.yawDegS` → `SpeedProvider.setYaw` | garis dihaluskan per waktu, diteruskan lurus, memudar (bukan hilang-timbul); posisi mobil di peta = kecepatan + giroskop, GPS hanya mengoreksi, beku saat berhenti; jalan digeser agar mobil tetap di badan jalan searah (≤ 15 m, sisi kiri bila dua arah); fix GPS akurasi > 40 m diabaikan. Dijaga `LaneSmootherTest`, `EgoPoseFilterTest`, `RoadSnapTest` |
| Default presisi (2026-12-10) | `VisionLaneAdas`, `LaneDeparture`, `PerceptionFusion.ttcAlert` | LDW detektor sendiri: kedua garis stabil ≥ 12 frame + lebar lajur 2,6–4,6 m, kondisi bertahan 400 ms, margin rendah/sedang/tinggi = −0,10/0/+0,15 m, lantai 50 km/h. FCW: koridor = ½ lebar mobil + 0,4 m, conf ≥ 0,45, TTC per `fcwSensitivity` (rendah 2,2/1,3 s · sedang 2,7/1,5 · tinggi 3,2/1,8) |
| Layar HP mati + Android Auto | `AdasService.carActive/uiVisible`, `AdasSession` (lifecycle), `src/phone/AndroidManifest.xml` (`foregroundServiceType camera\|location`) | MainActivity.onStop tidak menghentikan service selama sesi mobil aktif; sesi mobil berakhir & app tak tampil & bukan mode latar → service berhenti |
| Update dalam app | `update/AppUpdater.kt`, Pengaturan → Sistem, CI (secret `ADAS_KEYSTORE_B64/PASSWORD`, `RELEASES_TOKEN`) | APK `phone` ditandatangani kunci tetap; versionCode 1000 + nomor run; rilis `phone-N` di repo publik `pangageng/adas-mobile-releases` |

- Nama tampilan di HP = "ADAS Mobile" (`BuildConfig.APP_NAME`, `@string/app_name`); versi ditampilkan sebagai nomor build saja. Jangan menulis "Lajur" langsung di teks yang dilihat pengguna.
- Tanpa Android Auto, tampilan 3D + HUD tetap di layar HP (MainActivity sama seperti head unit).
- Uji nanti: deteksi lajur pada rekaman jalan Indonesia (garis pudar, marka putus-putus, malam, hujan), suhu HP saat
  kamera + YOLO + render jalan bersamaan, Android Auto di head unit nyata dan Desktop Head Unit (DHU).
