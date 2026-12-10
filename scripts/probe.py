#!/usr/bin/env python3
"""
Read-only device check for Lajur: what head unit and dashcam is this, and which support tier fits?

    python -I scripts/probe.py                       # the only adb device
    python -I scripts/probe.py -s 192.168.1.10:5555  # pick a device
    python -I scripts/probe.py --json                # machine-readable (for agents and issue reports)
    python -I scripts/probe.py --app com.example.dvr # the head unit's own dashcam app, if the owner named it
    python -I scripts/probe.py --host-only           # only this computer: vendor files, license, models

Not every head unit uses F-Vision: ask the owner which app they normally open for the dashcam. If they do not know
the package name, have them open that app on the head unit; the report lists the app on screen (`foreground_app`).

It only READS: getprop, wm size/density, the package list, USB descriptors from sysfs, and whether Lajur
is installed. It changes nothing on the device. The report leaves out anything identifying: no serial
numbers, IMEI, accounts, Wi-Fi names, IP addresses or location, and only says whether license.properties
exists, never what is in it. That makes the --json output safe to paste into a GitHub issue.

Tiers (see PROMPT.md):
  0  try it   : DEMO, session replay, 3D view, navigation, weather. Any compatible device.
  1  camera   : generic USB/phone camera with Lajur's own YOLO. Not available yet (roadmap).
  2  full     : F-Vision USB dashcam + its vendor libraries + the dashcam's own ADAS license.
"""
import argparse
import importlib.util
import json
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP_ID = "com.customadas.teslakw"
MIN_SDK = 26
REQUIRED_ABI = "armeabi-v7a"
FVISION_USB = {("1902", "3241"), ("1902", "3333")}   # res/xml/fvision_usb_filter.xml
FVISION_PKG = "com.fvision.camera"
# Stock dashcam / DVR apps seen on head units. They may hold the USB camera while Lajur runs.
KNOWN_DASHCAM_PKGS = {FVISION_PKG: "F-Vision", "com.dofun.recorder": "DoFun recorder"}
DASHCAM_HINT = re.compile(r"(dvr|dashcam|recorder|carcam|adas|uvc|fvision)", re.I)
PROPS = [
    "ro.product.manufacturer", "ro.product.brand", "ro.product.model", "ro.product.device",
    "ro.board.platform", "ro.hardware", "ro.build.version.release", "ro.build.version.sdk",
    "ro.product.cpu.abilist",
]
USB_SCRIPT = (
    "for d in /sys/bus/usb/devices/*; do "
    "if [ -f $d/idVendor ]; then "
    "echo \"DEV|$(cat $d/idVendor)|$(cat $d/idProduct)|$(cat $d/manufacturer 2>/dev/null)|$(cat $d/product 2>/dev/null)\"; "
    "fi; done; "
    "for i in /sys/bus/usb/devices/*:*; do "
    "if [ -f $i/bInterfaceClass ]; then echo \"IF|$(basename $i)|$(cat $i/bInterfaceClass)\"; fi; done"
)


class Adb:
    """Runs `adb [-s serial] ...`. Replaced by a fake in tests."""

    def __init__(self, serial=None, exe=None):
        self.exe = exe or shutil.which("adb")
        self.serial = serial

    def run(self, *args, timeout=20) -> str:
        if not self.exe:
            raise RuntimeError("adb not found on PATH (install Android platform-tools)")
        cmd = [self.exe] + (["-s", self.serial] if self.serial else []) + list(args)
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout,
                           encoding="utf-8", errors="replace")
        if r.returncode != 0:
            raise RuntimeError((r.stderr or r.stdout).strip() or f"adb exited {r.returncode}")
        return r.stdout

    def shell(self, script: str) -> str:
        return self.run("shell", script)


def load_vendor_files() -> dict:
    """setup_vendor.FILES without relying on sys.path (python -I leaves the script folder out)."""
    spec = importlib.util.spec_from_file_location("lajur_setup_vendor", os.path.join(ROOT, "scripts", "setup_vendor.py"))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod.FILES


def host_report(root: str = ROOT) -> dict:
    files = load_vendor_files()
    vendor = {name: os.path.isfile(os.path.join(dest, name)) for name, (dest, _sha, _hint) in files.items()}
    assets = os.path.join(root, "app", "src", "main", "assets")
    models = sorted(f for f in os.listdir(assets) if f.endswith(".tflite")) if os.path.isdir(assets) else []
    return {
        "vendor_files": vendor,
        "vendor_complete": all(vendor.values()),
        "license_properties": os.path.isfile(os.path.join(root, "license.properties")),
        "yolo_models": models,
    }


def parse_usb(text: str) -> list:
    devices, video_ifaces = [], set()
    for line in text.splitlines():
        parts = line.strip().split("|")
        if parts[0] == "DEV" and len(parts) >= 5:
            vid, pid = parts[1].lower(), parts[2].lower()
            if vid == "1d6b":          # Linux Foundation root hubs
                continue
            devices.append({"vid": vid, "pid": pid, "manufacturer": parts[3].strip(), "product": parts[4].strip()})
        elif parts[0] == "IF" and len(parts) >= 3 and parts[2].strip().lower() == "0e":
            video_ifaces.add(parts[1])
    return devices, len(video_ifaces)


def parse_wm(text: str):
    """`wm size` / `wm density`: prefer the override value when one is set."""
    found = dict(re.findall(r"(Physical|Override) (?:size|density): (\S+)", text))
    return found.get("Override") or found.get("Physical")


def parse_foreground(text: str) -> str:
    """`dumpsys activity activities` → package of the resumed (on-screen) activity, or ''."""
    m = re.search(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)[:=].*?\s([A-Za-z0-9_.]+)/", text)
    return m.group(1) if m else ""


def device_report(adb: Adb, app: str = "") -> dict:
    props = {}
    raw = adb.shell("; ".join(f"echo \"{p}=$(getprop {p})\"" for p in PROPS))
    for line in raw.splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    sdk = int(props.get("ro.build.version.sdk") or 0)
    abis = [a for a in props.get("ro.product.cpu.abilist", "").split(",") if a]

    usb, uvc_ifaces = parse_usb(adb.shell(USB_SCRIPT))
    pkgs = sorted(l.split(":", 1)[1].strip() for l in adb.shell("pm list packages").splitlines() if l.startswith("package:"))
    dashcam_apps = [{"package": p, "known_as": KNOWN_DASHCAM_PKGS.get(p, "")}
                    for p in pkgs if p in KNOWN_DASHCAM_PKGS or (DASHCAM_HINT.search(p) and p != APP_ID)]
    if app and app != APP_ID and app in pkgs and all(a["package"] != app for a in dashcam_apps):
        dashcam_apps.append({"package": app, "known_as": "named by owner"})
    running = []
    for entry in dashcam_apps:
        if adb.shell(f"pidof {entry['package']} || true").strip():
            running.append(entry["package"])
    foreground = parse_foreground(adb.shell("dumpsys activity activities | grep -m 3 -E 'ResumedActivity'"))

    lajur = None
    if APP_ID in pkgs:
        m = re.search(r"versionName=(\S+)", adb.shell(f"dumpsys package {APP_ID} | grep versionName"))
        lajur = m.group(1) if m else "installed"
    home = adb.shell("cmd package resolve-activity --brief -a android.intent.action.MAIN "
                     "-c android.intent.category.HOME | tail -n 1").strip()

    return {
        "manufacturer": props.get("ro.product.manufacturer", ""),
        "brand": props.get("ro.product.brand", ""),
        "model": props.get("ro.product.model", ""),
        "device": props.get("ro.product.device", ""),
        "platform": props.get("ro.board.platform", "") or props.get("ro.hardware", ""),
        "android": props.get("ro.build.version.release", ""),
        "sdk": sdk,
        "abis": abis,
        "display": parse_wm(adb.shell("wm size")),
        "density": parse_wm(adb.shell("wm density")),
        "usb_devices": usb,
        "usb_video_interfaces": uvc_ifaces,
        "dashcam_apps": dashcam_apps,
        "dashcam_apps_running": running,
        "stock_app": app or "",
        "stock_app_installed": bool(app) and app in pkgs,
        "foreground_app": foreground,
        "home_app": home.split("/")[0] if "/" in home else home,
        "lajur_installed": lajur,
    }


def decide(dev, host) -> dict:
    """Pure: support tier, reasons and next steps. dev may be None (--host-only)."""
    steps, notes = [], []
    if host and not host["yolo_models"]:
        steps.append("Export the YOLO model: python scripts/export_yolo.py --sizes 416")
    if dev is None:
        return {"tier": None, "compatible": None, "notes": ["No device checked (--host-only)."], "next_steps": steps}

    problems = []
    if dev["sdk"] and dev["sdk"] < MIN_SDK:
        problems.append(f"Android SDK {dev['sdk']} is below Lajur's minSdk {MIN_SDK} (Android 8.0).")
    if REQUIRED_ABI not in dev["abis"]:
        problems.append(f"The device cannot run 32-bit ARM apps ({REQUIRED_ABI} missing from {','.join(dev['abis']) or '?'}).")
    if problems:
        return {"tier": None, "compatible": False, "notes": problems + ["Lajur cannot run on this device."],
                "next_steps": ["Stop here. Please file a device report so the device list stays accurate."]}

    fv_usb = any((u["vid"], u["pid"]) in FVISION_USB for u in dev["usb_devices"])
    fv_app = any(a["package"] == FVISION_PKG for a in dev["dashcam_apps"])
    stock = dev.get("stock_app") or ""
    if stock and not dev.get("stock_app_installed"):
        notes.append(f"The app named as the dashcam app ({stock}) is not installed. Check the package name: "
                     "have the owner open the dashcam app and run the probe again (see foreground_app).")
        stock = ""
    if not stock:
        stock = FVISION_PKG if fv_app else ""
    tier = 2 if fv_usb or stock == FVISION_PKG else 0
    candidate = bool(stock) and stock != FVISION_PKG
    if fv_usb:
        notes.append("F-Vision dashcam found on USB.")
    elif stock == FVISION_PKG:
        notes.append("F-Vision app installed, but no F-Vision dashcam on USB right now (plugged in? ACC on?).")
    elif candidate:
        notes.append(f"The dashcam app is {stock}, not F-Vision. Lajur can use it only if it carries the same "
                     "F-Vision / adasplus libraries: check with setup_vendor (dry run). Lajur's camera code also only "
                     "opens USB dashcams 1902:3241 / 1902:3333; others need a code change (send a device report).")
    elif dev["usb_video_interfaces"]:
        notes.append("A USB video camera is attached, but it is not an F-Vision dashcam. Generic cameras (tier 1) "
                     "are on the roadmap; until then Lajur runs in DEMO / replay mode. A device report helps.")
    else:
        notes.append("No supported dashcam found: Lajur runs in DEMO / replay mode (tier 0).")
    if not stock and dev["dashcam_apps"]:
        notes.append("Possible dashcam apps: " + ", ".join(a["package"] for a in dev["dashcam_apps"]) +
                     ". Ask the owner which one they use (or have them open it and run the probe again with --app).")
    if dev["dashcam_apps_running"]:
        notes.append("Running now: " + ", ".join(dev["dashcam_apps_running"]) +
                     ". Two apps reading the dashcam at once stall the camera; ask the owner before stopping it.")

    pkg_arg = f" --package {stock}" if stock else ""
    if candidate and host is not None and not host["vendor_complete"]:
        steps.append(f"Check whether {stock} carries usable libraries: python -I scripts/setup_vendor.py "
                     f"--from-device{pkg_arg} --dry-run. All five files matching = tier 2 is possible; otherwise "
                     "stay at tier 0 and send a device report.")
    if tier == 2 and host is not None:
        if not host["vendor_complete"]:
            steps.append("Install the vendor files from the device: python -I scripts/setup_vendor.py --from-device"
                         + pkg_arg + " (add --source <file> for any it cannot find)")
        if not host["license_properties"]:
            steps.append("Copy the dashcam's ADAS license from the stock dashcam app without showing it: "
                         f"python -I scripts/license_from_device.py{pkg_arg} (add --launch only with the owner's consent)")
    steps.append("Build: gradlew testHeadunitDebugUnitTest assembleHeadunitDebug, then install with scripts/install.ps1 or install.sh")
    if dev["lajur_installed"]:
        notes.append(f"Lajur {dev['lajur_installed']} is already installed.")
    return {"tier": tier, "compatible": True, "notes": notes, "next_steps": steps}


def render_text(report: dict) -> str:
    out = []
    d, h, v = report.get("device"), report.get("host"), report["verdict"]
    if d:
        out.append(f"Device   : {d['manufacturer']} {d['model']} ({d['device']}, {d['platform']})")
        out.append(f"Android  : {d['android']} (SDK {d['sdk']}), ABIs {','.join(d['abis'])}")
        out.append(f"Display  : {d['display']} @ {d['density']} dpi, home app {d['home_app']}")
        usb = ", ".join(f"{u['vid']}:{u['pid']} {u['product']}".strip() for u in d["usb_devices"]) or "none"
        out.append(f"USB      : {usb} (video interfaces: {d['usb_video_interfaces']})")
        apps = ", ".join(a["package"] for a in d["dashcam_apps"]) or "none"
        out.append(f"Dashcam apps: {apps}; on screen now: {d['foreground_app'] or '?'}")
    if h:
        missing = [n for n, ok in h["vendor_files"].items() if not ok]
        out.append(f"Host     : vendor files {'complete' if not missing else 'missing ' + ', '.join(missing)}; "
                   f"license.properties {'present' if h['license_properties'] else 'absent'}; "
                   f"models {', '.join(h['yolo_models']) or 'none'}")
    tier = v["tier"]
    out.append("")
    out.append("Tier     : " + ({0: "0 (try it: DEMO / replay)", 1: "1 (generic camera)", 2: "2 (full: F-Vision)"}
                                 .get(tier, "not supported" if v["compatible"] is False else "unknown")))
    out += [f"  - {n}" for n in v["notes"]]
    if v["next_steps"]:
        out.append("Next steps:")
        out += [f"  {i}. {s}" for i, s in enumerate(v["next_steps"], 1)]
    return "\n".join(out)


def main() -> int:
    ap = argparse.ArgumentParser(description="Read-only Lajur device check")
    ap.add_argument("-s", "--serial", help="adb device serial or host:port")
    ap.add_argument("--json", action="store_true", help="JSON output (safe to share)")
    ap.add_argument("--host-only", action="store_true", help="skip the device, check this computer only")
    ap.add_argument("--app", default="", help="package of the head unit's own dashcam app, as named by the owner")
    a = ap.parse_args()

    dev = None
    if not a.host_only:
        try:
            dev = device_report(Adb(a.serial), a.app)
        except (RuntimeError, subprocess.TimeoutExpired) as e:
            print(f"Cannot reach the device over adb: {e}", file=sys.stderr)
            print("Check: Developer options > USB / wireless debugging, `adb devices`, then retry "
                  "(or use --host-only).", file=sys.stderr)
            return 2
    host = host_report()
    report = {"probe": 1, "device": dev, "host": host, "verdict": decide(dev, host)}
    print(json.dumps(report, indent=2, ensure_ascii=False) if a.json else render_text(report))
    return 0


if __name__ == "__main__":
    sys.exit(main())
