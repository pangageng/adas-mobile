# Contributing to Lajur

Thanks for helping. Bug reports, device test results and pull requests are welcome.
By contributing you agree that your contribution is licensed under the
[GNU AGPL-3.0](LICENSE).

## Build and test

Requirements: JDK 17, Android SDK (platform 34), NDK 25.1.8937393, CMake 3.22.1.

```bash
./gradlew testHeadunitDebugUnitTest assembleHeadunitDebug
```

On Windows use `gradlew.bat`. The build works **without** the vendor files and
without `license.properties`; the app then runs in DEMO / replay / YOLO-only mode.
To use a real F-Vision dashcam, install the vendor files from your own F-Vision
APK with `scripts/setup_vendor.py` (see [THIRD_PARTY.md](THIRD_PARTY.md)).

Every pull request must pass `testDebugUnitTest` and `assembleDebug` (CI runs both).
Add or update unit tests for logic you change.

## Device reports

Tried Lajur on another head unit or dashcam? That is one of the most useful contributions. Run
`python -I scripts/probe.py --json` (read-only, leaves out identifiers) and open a **Device report** issue, or
add `devices/<brand>-<model>/` as [`devices/README.md`](devices/README.md) describes and run
`python -I scripts/gen_device_table.py`. Python checks: `python -I -m unittest discover -s scripts -p "test_*.py"`.

Using a coding agent? [`PROMPT.md`](PROMPT.md) is the setup procedure and [`AGENTS.md`](AGENTS.md) routes
agents to the right job.

## Project rules (non-negotiable)

These come from `AGENTS.md` §2–3:

1. **32-bit only.** `abiFilters` stays `armeabi-v7a`. Do not add `arm64-v8a`
   or dependencies that only ship 64-bit native code. The target head unit and
   the vendor libraries are 32-bit.
2. **No allocations in the hot path.** No `ByteArray`, `FloatArray`, `List`,
   `ArrayList` or string concatenation in the per-frame camera callback, the
   ADAS/YOLO workers or `onDrawFrame()`. Use pre-allocated buffers and pools.
3. **`WorldState` is immutable.** It is the read-only contract between
   perception and the renderer; never mutate it after creation and do not change
   its fields without discussion.
4. **Do not rename JNI shims.** Classes under `com.huiying.*`,
   `com.serenegiant.*` and `com.adasplus.*` must match the native libraries.
   Run `python -I scripts/verify_jni_contract.py` after touching them.
5. **Never commit vendor files or credentials.** No `libAdasLib.so`,
   `libuvccamera-lib.so`, vendor `libcrypto.so`, ADAS `.dat` files, or
   `license.properties`. CI fails if the APK contains vendor libraries.
6. **UI text is in English and Indonesian.** Every string the driver sees (HUD,
   settings, voice prompts, turn instructions, notifications) is written in both
   languages at the place it is used: `tr("English", "Indonesia")` from
   `util/I18n.kt`. Numbers go through `fmt(...)` so the decimal separator follows
   the language. English is the default. Code comments may be Indonesian or
   English; docs for contributors are English.

## Pull requests

- Keep each PR focused on one change and describe how you tested it
  (unit tests, DEMO mode, replay, or on a real head unit).
- Mention if the change was **not** tested on a device.
- Do not include logs, screenshots or recordings that show license values,
  device identifiers or precise locations.

Security issues: see [SECURITY.md](SECURITY.md).
