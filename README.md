<a id="top"></a>

<div align="center">

<img src="docs/readme/banner.svg" alt="Lajur" width="100%">

**English** · [Bahasa Indonesia](README.id.md)

[Features](#-features) · [Demo](#-demo) · [Quick start](#-quick-start) · [Architecture](#%EF%B8%8F-architecture) · [Roadmap](#%EF%B8%8F-roadmap) · [FAQ](#-faq)

![Version](https://img.shields.io/badge/version-1.10.0-2f7bff?style=flat-square)
![Android](https://img.shields.io/badge/Android-12-3ddc84?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-armeabi--v7a-555?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7f52ff?style=flat-square&logo=kotlin&logoColor=white)
![OpenGL ES](https://img.shields.io/badge/OpenGL%20ES-3.0-5586a4?style=flat-square&logo=opengl&logoColor=white)
![TFLite](https://img.shields.io/badge/YOLOv8n-INT8%20GPU-ff6f00?style=flat-square&logo=tensorflow&logoColor=white)
![Tests](https://img.shields.io/badge/unit%20tests-262%20passing-success?style=flat-square)
![License](https://img.shields.io/badge/license-AGPL--3.0-blue?style=flat-square)

**Turn an ordinary dashcam and an Android head unit into a live 3D driver assistant —<br>
object detection, collision & lane warnings, navigation, and a co-driver that speaks English or Indonesian.**

</div>

<br>

<div align="center">
  <img src="docs/readme/demo.gif" alt="Lajur demo: navigation, collision and lane warnings, speed limit, rain, storm, fog, card mode" width="800">
  <br><sub>PC preview renders at the head unit's 2000×1200 resolution — not device recordings.</sub>
</div>

## 🧭 Start here

| You have | Go to |
|---|---|
| **An AI coding agent** (Claude Code, Codex, Gemini CLI, Cursor…) and an Android head unit | [Set up with an AI agent](#-set-up-with-an-ai-agent): paste [`PROMPT.md`](PROMPT.md). The agent checks your head unit and dashcam, picks a tier and installs Lajur, asking before every change. |
| **A Topway TS10s + F-Vision dashcam**, no agent | [By hand](#by-hand), then [Live camera & ADAS](#live-camera--adas-f-vision-compatible-dashcams). |
| **Another head unit or dashcam** | Check [Supported devices](#supported-devices), run `python -I scripts/probe.py`, and send a [device report](https://github.com/malikabdl/Lajur/issues/new?template=device_report.yml). |
| **Just curious** | The [demo](#-demo) below. |

## 📑 Contents

- [Start here](#-start-here)
- [Why Lajur?](#-why-lajur)
- [Features](#-features)
- [Demo](#-demo)
- [Hardware](#-hardware)
- [Quick start](#-quick-start)
- [Architecture](#%EF%B8%8F-architecture)
- [Tooling](#-tooling)
- [Privacy](#-privacy)
- [Roadmap](#%EF%B8%8F-roadmap)
- [FAQ](#-faq)
- [Credits](#-credits)
- [License](#-license)

## 💡 Why Lajur?

Aftermarket Android head units are everywhere in Indonesia, and many ship with a USB dashcam that comes with an
**ADAS license** — yet the stock app only draws a few lines over the camera feed. Lajur (*Indonesian for "lane"*)
takes that same camera and builds a full **3D picture of the road**: who is ahead, how fast you're closing in,
where your lane is, where you're going, and what the weather is doing — all on-device, tuned for a modest 32-bit chip.

## ✨ Features

| | | |
|:---:|---|---|
| 🚗 | **3D road view** | Cars, trucks, buses, motorbikes, pedestrians, and traffic lights on real OpenStreetMap roads. Chase or top-down camera, rounded models with distance LOD. |
| 🎯 | **On-device detection** | YOLOv8n INT8 on the Mali-G52 GPU, Kalman tracking, distance and relative speed from one camera. |
| 📐 | **Visual calibration** | The live dashcam picture in Settings with the horizon and 5–30 m lines from the values you are editing. Measure an object with a tape and Lajur fits the field of view and horizon for you. |
| ⚠️ | **Collision & lane warnings** | FCW and LDW with spoken alerts, red/orange screen edges, and a big "REM!" (brake!) banner. |
| 🧭 | **Navigation** | Address search, routing, turn cards with a "then …" preview, voice guidance; can mirror Google Maps / Waze. |
| 🚦 | **Smart co-driver** | OSM speed limits, "the car ahead has moved off", traffic lights ("it's green", long red), speed cameras and toll gates ahead, rest reminders, incident clips, trip summaries. |
| 🌧️ | **Live weather & lights** | Rain, drizzle, fog, overcast, thunderstorms, and snow on screen; headlights switch on at night or in tunnels. |
| 🌓 | **Day / night** | Theme fades with the real sun position. |
| 🪟 | **Card & widget** | Lives in the head unit's home-screen map card, plus a 4×2 widget. |
| 🌡️ | **Thermal-aware** | Frame rate, detection rate, and 3D detail scale down as the unit heats up. |
| 🎞️ | **Record & replay** | Record sessions or datasets, replay them in-app, export annotated MP4 on a PC. |

<p align="right"><a href="#top">back to top ↑</a></p>

## 🎬 Demo

<table>
<tr>
<td width="50%"><img src="docs/preview/v131_fcw_kritis_malam.png" alt="Collision warning"><br><sub><b>Forward-collision warning</b> — edge glow, banner, dashed distance tail</sub></td>
<td width="50%"><img src="docs/preview/v131_ldw_kiri_siang_label.png" alt="Lane departure"><br><sub><b>Lane departure</b> — the crossed line pulses red</sub></td>
</tr>
<tr>
<td><img src="docs/preview/v17_hujan_malam.png" alt="Rain at night"><br><sub><b>Heavy rain at night</b> — headlight beams, glowing tail lights</sub></td>
<td><img src="docs/preview/v12_night_over.png" alt="Speed limit"><br><sub><b>Over the limit</b> — sign from OpenStreetMap, speed turns red</sub></td>
</tr>
<tr>
<td><img src="docs/preview/v110_tol_siang.png" alt="Toll gate"><br><sub><b>Toll gate ahead</b> — from OpenStreetMap, drawn across the road, spoken 500 m before</sub></td>
<td><img src="docs/preview/v19_green_light_night.png" alt="Green light"><br><sub><b>"The light is green"</b> — when you are stopped and the light ahead turns green</sub></td>
</tr>
<tr>
<td colspan="2"><img src="docs/preview/v110_kalibrasi.png" alt="Calibration preview"><br><sub><b>Camera calibration you can see</b> — default values read a car at 8 m as 22 m; after measuring, 8.1 m (illustration, synthetic road)</sub></td>
</tr>
</table>

<details>
<summary><b>More screenshots</b> (weather, settings, card mode, 3D models)</summary>
<br>

| | |
|---|---|
| <img src="docs/preview/v17_cuaca_semua.png" alt="All weather"> | <img src="docs/preview/v14_pengaturan_siang.png" alt="Settings"> |
| All weather effects | Settings — 8 groups + search |
| <img src="docs/preview/v13_card_night.png" alt="Card mode"> | <img src="docs/preview/v16_ego_siang.png" alt="3D models"> |
| Home-screen card mode | 3D models: boxes vs rounded |
| <img src="docs/preview/v15_g1_daftar_belokan_malam.png" alt="Turn list"> | <img src="docs/preview/v11_widget.png" alt="Widget"> |
| Upcoming turns list | Home-screen widget |
| <img src="docs/preview/v19_speed_camera_rain.png" alt="Speed camera"> | <img src="docs/preview/v19_check_engine_night.png" alt="Check engine"> |
| Speed camera ahead, in the rain | OBD fault code warning |
| <img src="docs/preview/v110_tol_malam.png" alt="Toll gate at night"> | <img src="docs/preview/v19_settings_obd_night.png" alt="OBD settings"> |
| Toll gate at night | OBD engine data in Settings |

Full gallery: [`docs/preview/galeri_ui.html`](docs/preview/galeri_ui.html) (open in a browser).

</details>

## 🔧 Hardware

| Part | Used here |
|---|---|
| Head unit | Topway TS10s · Unisoc UIS7862 · Android 12 · 2000×1200 · **32-bit only** |
| Camera | F-Vision USB dashcam, 1280×720, with its own ADAS license |
| Optional | ELM327 Bluetooth OBD-II adapter for precise speed |

### Supported devices

Lajur needs Android 8.0+ that can run 32-bit ARM apps (`armeabi-v7a`). What works depends on the camera:

| Tier | You need | You get |
|---|---|---|
| **0 · try it** | Any compatible head unit or phone | DEMO, session replay, 3D view, navigation, weather |
| **1 · camera** | A generic USB or phone camera | *Not yet — on the [roadmap](#%EF%B8%8F-roadmap)* |
| **2 · full** | F-Vision USB dashcam, its vendor files and its own ADAS license | Live camera, lane & collision warnings, YOLO, everything |

Head units people have run Lajur on (from [`devices/`](devices/)):

<!-- devices:start -->
| Head unit | Android · SoC | Dashcam | Tier | Status | Tested |
|---|---|---|---|---|---|
| [Topway TS10s](devices/topway-ts10s/) | 12 · Unisoc UIS7862 | F-Vision USB (1902:3241) | 2 · full | ✅ works | 1.2.1 · 2026-12-06 |
<!-- devices:end -->

Tried it on something else? Send a [device report](https://github.com/malikabdl/Lajur/issues/new?template=device_report.yml) — it adds a row here.

## 🚀 Quick start

### 🤖 Set up with an AI agent

Clone this repo, open your coding agent (one that can run shell commands) in it on a computer that reaches the head
unit over ADB, and paste the prompt from [`PROMPT.md`](PROMPT.md) with your head unit and dashcam filled in. The agent:

1. connects over ADB and runs the read-only check [`scripts/probe.py`](scripts/probe.py);
2. backs up the package list and settings, and writes a restore list for anything it changes;
3. picks the tier your hardware supports, and for an F-Vision dashcam pulls the vendor files from **your own**
   head unit (`setup_vendor.py --from-device`);
4. builds, installs and verifies Lajur with screenshots and logs, then closes ADB again.

It asks before anything that changes the head unit. Your ADAS license is copied from the head unit's own dashcam app
by a script that never shows it — not to you, not to the agent.

> [!WARNING]
> Do all of this with the car **parked**.

### By hand

```powershell
# 1. Toolchain: JDK 17, Android SDK, NDK
powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1

# 2. YOLO model (.tflite files are not stored in Git)
python scripts\export_yolo.py --sizes 416

# 3. Test + build — runs in DEMO / replay mode without the vendor files below
.\gradlew.bat testHeadunitDebugUnitTest assembleHeadunitDebug

# 4. Install over wireless ADB
powershell -File scripts\install.ps1 -Device 192.168.1.10:44867
```

### Live camera & ADAS (F-Vision-compatible dashcams)

The F-Vision / adasplus native libraries and models are **not included** — they belong to their owners. Lajur takes
them, and your dashcam's ADAS license, from the dashcam app already on **your** head unit. That app is F-Vision on the
reference device; other head units ship their own app, so first find its package: open it on the head unit and run
`python -I scripts/probe.py` (it shows `foreground_app`).

```powershell
python -I scripts\setup_vendor.py --from-device --package <dashcam app> --dry-run   # does it carry usable files?
python -I scripts\setup_vendor.py --from-device --package <dashcam app>             # install them
python -I scripts\license_from_device.py --package <dashcam app> --launch           # license -> license.properties, shows nothing
```

`setup_vendor.py` can also read an APK, zip or folder you already have (`--source <path>`). It checks every file's
SHA-256 against the tested versions; without them the app shows "Pustaka F-Vision tidak terpasang" and runs in DEMO /
replay mode. `license_from_device.py` works because the ADAS SDK logs the license once ADAS is activated in the dashcam
app; if yours does not, fill `license.properties` in from `license.properties.example` yourself. The license belongs to
your dashcam: never share it.

> [!NOTE]
> A dashcam app other than F-Vision works only if it carries the same libraries (all five files "cocok") and the dashcam
> uses USB ID `1902:3241` or `1902:3333`. Anything else needs a code change — please send a device report.

> [!TIP]
> Force-stop the dashcam app first — two apps reading the dashcam at once stall the camera.

<details>
<summary><b>Expected log on first start</b></summary>

```
AdasEngine  : verifyResult = 1
AdasPipeline: ADAS init=true state=READY
AdasPipeline: YOLO init=true backend=GPU
BirdEyeRenderer: Renderer siap: Mali-G52 ...
CustomAdas  : STATS render=20.0 pipe=15.0 ...
```

Full device test steps: [`docs/STATUS.md`](docs/STATUS.md).
</details>

<p align="right"><a href="#top">back to top ↑</a></p>

## 🏗️ Architecture

```mermaid
flowchart LR
    CAM[F-Vision dashcam<br/>USB · I420 1280×720] --> RB[(Ring buffer<br/>3 slots · zero-alloc)]
    RB --> ADAS[libAdasLib<br/>lanes + FCW]
    RB --> YOLO[YOLOv8n INT8<br/>GPU delegate]
    ADAS --> FUS[PerceptionFusion<br/>homography + Kalman]
    YOLO --> FUS
    GPS[GPS / OBD-II] --> FUS
    FUS --> WS{{WorldState<br/>immutable}}
    WS --> R3D[BirdEyeRenderer<br/>OpenGL ES 3.0]
    WS --> HUD[Compose HUD]
    WS --> AST[AssistCenter<br/>voice · limits · incidents]
    NET[OSM · OSRM · Open-Meteo] --> R3D
    NET --> HUD
```

<details>
<summary><b>Package map</b></summary>

| Package | Responsibility |
|---|---|
| `camera/` | Frame sources (dashcam ENDPOINT/NOR, session replay), ring buffer |
| `adas/` | JNI wrapper for libAdasLib, local license provisioning |
| `yolo/` | TFLite engine, NEON preprocessing, adaptive scheduler |
| `fusion/` | Ground projection, Kalman tracking, automatic horizon |
| `render/` | 3D renderer, GLSL shaders, object shapes, palettes |
| `ui/` | HUD, map panel, turn cards, Settings |
| `nav/` | Geocoding, routing, map matching, voice |
| `assist/` | Speed limits, lead-car departure, rest, trips, headlights |
| `weather/` | Open-Meteo → screen effects |
| `map/` | Roads + speed limits from Overpass (cached) |

</details>

**Design rules:** 32-bit only · zero allocation in the frame and draw paths · immutable `WorldState` between
perception and rendering. Contracts and per-version engineering notes live in [`AGENTS.md`](AGENTS.md) (Indonesian).

## 🧰 Tooling

| Script | What it does |
|---|---|
| `install` · `logcat_jni` · `benchmark` · `thermal_monitor` (`.ps1` / `.sh`) | Install, watch logs, measure FPS/CPU, log temperature |
| `export_yolo.py` · `compare_models.py` | Export YOLOv8 → TFLite INT8, A/B models (P/R/F1, latency) |
| `autolabel.py` · `dataset_report.py` · `finetune_yolo.py` · `colab_finetune.ipynb` | Indonesian road dataset → fine-tuning |
| `session_view.py` | Recorded session → annotated MP4 |
| `verify_jni_contract.py` | Check JNI signatures against the native libraries |
| `probe.py` · `setup_vendor.py` · `license_from_device.py` | Read-only device check and support tier · install vendor files from your device or APK · copy the ADAS license from the stock app without showing it |
| `gen_device_table.py` | Rebuild the supported-devices tables from `devices/*/device.json` |

## 🔒 Privacy

Camera frames never leave the head unit. The only outbound requests:

| Service | Sends | When | Off switch |
|---|---|---|---|
| OpenStreetMap tiles / Overpass | Map area around the car | Fetching maps | Settings → OSM map |
| Nominatim / OSRM | Search text, start, destination | Searching / routing | Don't navigate |
| Open-Meteo | Coordinates rounded to ±11 km | ≤ every 10 min | Settings → Internet weather |

No accounts, generic User-Agent. Trips, incidents, and recordings are stored on the device only.

<p align="right"><a href="#top">back to top ↑</a></p>

## 🗺️ Roadmap

- [x] 3D bird's-eye view, YOLO + Kalman fusion, FCW / LDW
- [x] Navigation with OSM, Google Maps / Waze mirroring
- [x] Smart co-driver: speed limits, lead-car departure, rest, incidents, trips
- [x] Modern UI, home-screen card & widget
- [x] Rounded 3D models, weather effects, automatic headlights
- [x] Traffic lights ("the light is green"), OSM speed cameras, OBD engine data (temperature, RPM, battery, fault codes)
- [x] Agent-guided setup ([`PROMPT.md`](PROMPT.md)), device probe and device list
- [x] Toll gates from OSM, camera calibration with a live dashcam preview
- [ ] Road test of v1.2.2 – v1.10.0 on the TS10s
- [ ] YOLO fine-tuned on Indonesian roads (motorbike-dense traffic, angkot)
- [x] Any Android camera (Camera2) when there is no F-Vision dashcam: object detection only
- [ ] Generic build: own lane detection, 64-bit
- [x] English UI option (default; Indonesian in Settings → Display)

## ❓ FAQ

<details>
<summary><b>Does it work with my dashcam / head unit?</b></summary>

Not yet, unless it's an F-Vision dashcam on a 32-bit Android head unit. A generic build is on the roadmap. You can
still explore everything in DEMO mode.
</details>

<details>
<summary><b>Do I need an account for maps or weather?</b></summary>

No. OpenStreetMap, OSRM, Nominatim, and Open-Meteo are used without accounts or API keys (non-commercial use).
</details>

<details>
<summary><b>How fast is it on the TS10s?</b></summary>

Measured while parked (v1.2.1): camera 15 fps, ADAS 10 fps, YOLO 7–8 fps (65–122 ms on GPU), 3D render 18–20 fps,
55–59 °C.
</details>

<details>
<summary><b>The distance to the car ahead is wrong. What do I do?</b></summary>

Calibrate the camera once, parked: Settings → Camera calibration. Set the camera height, then in step 3 put a car or
motorbike on the road in front at two distances you measured with a tape (for example 5 m and 15 m) and press
Compute. The dashcam picture shows the horizon and 5–30 m lines as you go. Uncalibrated, one TS10s read a motorbike at
8 m as 21 m.
</details>

<details>
<summary><b>Is this a safety system?</b></summary>

No — see the warning below.
</details>

## 🙏 Credits

[Ultralytics YOLOv8](https://github.com/ultralytics/ultralytics) (AGPL-3.0) ·
[TensorFlow Lite](https://www.tensorflow.org/lite) ·
[OpenCV](https://opencv.org/) ·
[osmdroid](https://github.com/osmdroid/osmdroid) ·
map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) ·
routing [OSRM / FOSSGIS](https://routing.openstreetmap.de/) ·
search [Nominatim](https://nominatim.org/) ·
weather by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0)

README structure inspired by [awesome-readme](https://github.com/matiassingers/awesome-readme).

## 📄 License

Copyright (C) 2026 malikabdl. Lajur is licensed under the [GNU AGPL-3.0](LICENSE). Third-party components and data are listed in
[`THIRD_PARTY.md`](THIRD_PARTY.md). The F-Vision / adasplus native libraries are **not** part of this project.

> [!WARNING]
> Lajur is a personal project and **not a certified safety system**. Keep your eyes on the road —
> warnings can be late, wrong, or missing.

---

