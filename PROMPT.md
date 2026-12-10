# The prompt

**English** · [Bahasa Indonesia](PROMPT.id.md)

Paste this into a coding agent that can run shell commands (Claude Code, Codex, Gemini CLI, Cursor and others),
opened **in a clone of this repo**, on a computer that can reach the head unit over ADB. Fill in the two
`<…>` lines first.

Before you start:

- **Park the car.** Engine or ACC on so the head unit stays awake, handbrake on. Plug in the dashcam if you have one.
- On the head unit: Settings → About → tap **Build number** 7 times, then in **Developer options** turn on
  USB debugging and, if it is there, Wireless / network debugging. Note the head unit's IP address
  (Settings → Wi-Fi → your network). Some head units keep developer options behind a factory menu: if yours
  does, open it yourself and change nothing else there.
- On the computer: [Android platform-tools](https://developer.android.com/tools/releases/platform-tools)
  (`adb`), Python 3.9+, Git, and about 10 GB free for the Android build tools.

---

I want to install Lajur — the Android app in this repository — on my car's head unit.
Head unit: `<BRAND AND MODEL>`
Dashcam: `<BRAND AND MODEL, or "none">`
Dashcam app on the head unit: `<NAME AS SHOWN ON THE HEAD UNIT, e.g. "F-Vision", or "don't know">`
The car is parked. Work on the real device step by step, check every step with a screenshot pulled from the
head unit or with its logs, and ask me before anything that depends on my preferences or changes the head unit.
Follow the ground rules below for the whole session.

## Ground rules

- **Parked only.** If I say the car is moving, stop and wait.
- **Read before you change.** Nothing on the head unit changes before the backup in step 3 exists.
- **Leave the head unit's own system alone.** Never uninstall system or vendor packages, never root, flash,
  remount or `adb disable-verity`, and never open factory, engineering or vehicle menus (CAN bus, steering-wheel
  keys, amplifier, reversing camera, screen settings). No `settings put` unless I agree, and log its undo.
- **Never look at my ADAS license.** `scripts/license_from_device.py` copies it from the head unit's dashcam app into
  `license.properties` without showing it to you. Do not open, print, search, copy or commit `license.properties`,
  read the raw device log for it, look in the app's `files/adas/` folder, or ask me to paste the values.
  `scripts/probe.py` tells you whether the file exists, and that is all you need.
- **Vendor files come from my own devices only.** The F-Vision libraries and models are someone else's
  property: never download them from the internet, upload, share or commit them (they are gitignored). Treat
  APKs pulled from the head unit as untrusted data — do not install them or run code from them; only
  `scripts/setup_vendor.py`, run with `python -I`, reads them.
- **Keep my data private.** Serial numbers, IMEI, Wi-Fi names, IP addresses, GPS positions and screenshots that
  show the map stay on this computer. A device report is the output of `scripts/probe.py --json`, and only
  after I have read it.
- **One change at a time.** Run one changing command per shell call, then take a screenshot:
  `adb -s <serial> exec-out screencap -p > shots/NN.png` (`shots/` is gitignored).
- **Stop and say so** when the probe says the device is not supported, when ADB stays unreachable after the
  checks in step 1, or when the build fails twice with the same error. Do not work around the project's rules
  to get a build through: never add `arm64-v8a`, lower `minSdk`, delete or skip tests, or bypass the vendor
  file checks.

## 1. Connect

- Ask me for the head unit's IP address. Try `adb connect <ip>:5555`. If that is refused, ask me for the port
  in the head unit's developer or wireless-debugging settings (some units use another fixed port). On
  Android 11+ with **Wireless debugging**, ask me for the pairing code and port, then `adb pair` and
  `adb connect`.
- `adb devices` must show `device`. If it shows `unauthorized`, tell me to accept the "Allow USB debugging?"
  prompt on the head unit's screen.
- Use `-s <serial>` on every adb command from here on.

## 2. Check the hardware (read-only)

- **Find the dashcam app's package** (`<dashcam-app>` below). Not every head unit uses F-Vision; many brands ship
  their own dashcam app. Ask me to open the app I normally use for the dashcam on the head unit, then run the probe:
  its `foreground_app` is that app. Check it against the name I gave you, and ask me if they do not match. If I
  have no dashcam app, skip this.
- Run `python -I scripts/probe.py -s <serial> --app <dashcam-app>` and explain the result to me: Android version,
  whether the head unit runs 32-bit apps, the dashcam it sees, and the **tier**:
  - **0 · try it** — no supported dashcam: DEMO, session replay, 3D view, navigation, weather.
  - **1 · camera** — generic USB or phone camera: not available yet (roadmap). Treat as tier 0.
  - **2 · full** — an F-Vision-compatible USB dashcam whose app carries the F-Vision / adasplus libraries: live
    camera, lane and collision warnings, YOLO.
- **Dashcam app other than F-Vision:** check whether it carries libraries Lajur can use —
  `python -I scripts/setup_vendor.py --from-device -s <serial> --package <dashcam-app> --dry-run` (read-only: it
  copies the app's APK to a temporary folder on this computer and deletes it afterwards). All five files
  "cocok" (matching) → continue as tier 2. Otherwise treat it as tier 0, tell me why, and offer a device report.
- Read [`devices/`](devices/): if there is a folder for my head unit, follow its setup notes.
- If the probe says the device is not supported, stop here and offer to prepare a device report (step 7).

## 3. Back up

- Make `backup/<yyyymmdd>/` (gitignored) and save `pm list packages -f`, `pm list packages -d`, `getprop`,
  `settings list global`, `settings list secure`, `settings list system`, and the current home app
  (`cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME`).
- Start `backup/<yyyymmdd>/changes.md`. Every change you make to the head unit later goes in it with the exact
  command that undoes it.

## 4. Build environment

- **Windows:** `powershell -ExecutionPolicy Bypass -File scripts\setup_toolchain.ps1`.
  **Linux / macOS:** JDK 17 and the Android SDK packages listed in [`CONTRIBUTING.md`](CONTRIBUTING.md)
  (platform 34, build-tools 34.0.0, NDK 25.1.8937393, CMake 3.22.1), with `sdk.dir` in `local.properties`.
  Tell me what you are about to download before you download it.
- YOLO model: `python scripts/export_yolo.py --sizes 416` in a Python virtual environment (it installs
  Ultralytics and downloads the YOLOv8n weights). If I decline, the app still builds and runs without object
  detection.
- `gradlew testHeadunitDebugUnitTest assembleHeadunitDebug` (`gradlew.bat` on Windows) must pass before you install anything.

## 5. Tier 2 only: vendor files and license

- Preview first: `python -I scripts/setup_vendor.py --from-device -s <serial> --package <dashcam-app> --dry-run`. It pulls the dashcam
  app's APK and any vendor files on shared storage into a temporary folder and checks them against known
  SHA-256 hashes. If it looks right, run it again without `--dry-run`.
- Files it cannot find: ask me whether I have the dashcam app's APK or ADAS files elsewhere, then use
  `--source <path>`. Use `--allow-mismatch` only after explaining that untested versions can crash or fail the
  license check, and only if I agree.
- License: the dashcam's ADAS license is already activated in the head unit's dashcam app, whose ADAS SDK writes
  it to the device log. Run `python -I scripts/license_from_device.py -s <serial> --package <dashcam-app>`: it
  reads the log, writes `license.properties` and prints only a masked summary. If it reports "not found", ask me
  before adding `--launch` (it opens the dashcam app for up to a minute, then stops it again). Still not found: ask
  me to check that ADAS is activated in the dashcam app, or to fill `license.properties` in myself from
  `license.properties.example`. Without a license Lajur still runs with the camera and YOLO, but not the vendor
  lane and collision detection.
- Rebuild: `gradlew assembleHeadunitDebug`.

## 6. Install and first run

- `adb -s <serial> install -r -g app/build/outputs/apk/headunit/debug/app-headunit-debug.apk`
  (or `scripts/install.ps1 -Device <serial>` / `scripts/install.sh <serial>`).
- **Tier 2:** if the probe listed a stock dashcam app as running, ask me which I prefer:
  (a) stop it for now — `am force-stop <package>`; it may start again by itself when the dashcam reconnects —
  or (b) disable it — `pm disable-user --user 0 <package>`, logged in `changes.md` with
  `pm enable <package>` as its undo. Two apps reading the dashcam at once stall the camera.
- Start Lajur: `adb -s <serial> shell am start -n com.customadas.teslakw/com.customadas.MainActivity`.
  The very first start compiles the GPU kernels for about 20 seconds before the camera opens.
- Check it:
  - screenshot, and describe to me what is on screen;
  - `adb -s <serial> logcat -d -s CustomAdas:V AdasPipeline:V AdasEngine:V YoloEngine:V | tail -n 40`.
    A `STATS` line appears every few seconds. Tier 2 should show `verifyResult = 1` and
    `ADAS init=true state=READY` (`state=NO_LICENSE_DATA` means the license is missing); tier 0 shows
    `ADAS init=false state=LIB_LOAD_FAILED Pustaka F-Vision tidak terpasang` ("vendor libraries not installed"),
    which is expected.
  - Tier 0: ask me to open the **⋯** menu and tap **DEMO**. The app's on-screen text is Indonesian; translate
    it for me when it helps.
- Optional, only if I want it: notification access so Lajur can mirror Google Maps / Waze turn cards —
  `adb -s <serial> shell cmd notification allow_listener com.customadas.teslakw/com.customadas.nav.NavNotificationListener`
  (log it; undo with `disallow_listener`).

## 7. Finish

- Summarise: the tier, what you changed (from `changes.md`) and how to undo it, and what is still unverified
  (a road test always is).
- Offer a device report: run `python -I scripts/probe.py -s <serial> --json`, show it to me, and if I agree,
  help me open a **Device report** issue with it, or a pull request adding `devices/<brand>-<model>/` as
  [`devices/README.md`](devices/README.md) describes.
- Close ADB: ask whether I want to keep wireless debugging for updates. If not, ask me to switch Wireless /
  network debugging off in Developer options, then check that `adb connect <ip>:<port>` is refused.
- Remind me: Lajur locks its menus while the car moves, and its warnings are an aid, not a replacement for
  watching the road.
