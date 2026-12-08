#!/usr/bin/env python3
# Xena: Android music player for S3 and WebDAV.
# Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
"""Drives Xena on an emulator and takes the README screenshots (see prepare.sh).

    python3 drive.py <debug APK> <output folder>

Clean status bar (demo mode), settings filled in with example values, then the real
test server, the library, an album playing and the media controls in the notification shade.
"""
import os
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

PKG = "com.ciccarelli.xena"
SERVER = "https://cloud.example.com:8443/"
EXAMPLE_URL = "https://cloud.example.com/music/"
ALBUM = "Elm Quartet - Night Studies"
TRACK = "Glass Garden"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], capture_output=True, text=True, check=check).stdout


def sh(cmd):
    return adb("shell", cmd)


def dump():
    """The current view hierarchy, or None if uiautomator cannot get it."""
    for _ in range(5):
        out = adb("shell", "uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml", check=False)
        if out.lstrip().startswith("<?xml"):
            return ET.fromstring(out)
        time.sleep(1)
    return None


def center(node):
    a, b = node.get("bounds")[1:-1].split("][")
    x1, y1 = map(int, a.split(","))
    x2, y2 = map(int, b.split(","))
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(rid=None, text=None, timeout=40, scroll=False, exact=False):
    """Centre of the first node with that id (in the app) or containing that text (case ignored)."""
    end = time.time() + timeout
    while time.time() < end:
        root = dump()
        if root is not None and any("isn't responding" in (n.get("text") or "") for n in root.iter("node")):
            # the emulator's own apps (often the launcher) sometimes hang: let them wait
            for n in root.iter("node"):
                if (n.get("text") or "") == "Wait":
                    x, y = center(n)
                    sh(f"input tap {x} {y}")
            time.sleep(1)
            continue
        if root is not None:
            for n in root.iter("node"):
                if rid and n.get("resource-id") == f"{PKG}:id/{rid}":
                    return center(n)
                label = (n.get("text") or "").lower()
                if text and (label == text.lower() if exact else text.lower() in label):
                    return center(n)
        if scroll:
            sh("input swipe 540 1800 540 900 300")
        time.sleep(1)
    print(adb("logcat", "-d", "-b", "crash", check=False))  # an app crash, if that is the reason
    print(adb("shell", "uiautomator dump /sdcard/ui.xml", check=False))
    subprocess.run(["adb", "shell", "screencap -p /sdcard/fail.png"], check=False)
    subprocess.run(["adb", "pull", "/sdcard/fail.png", "screenshots/fail.png"], check=False)
    raise SystemExit(f"not found: id={rid} text={text}")


def tap(**kw):
    x, y = find(**kw)
    sh(f"input tap {x} {y}")
    time.sleep(0.8)


def type_into(rid, value, clear=False):
    tap(rid=rid)
    if clear:
        sh("input keycombination 113 29")  # Ctrl+A
        sh("input keyevent 67")  # Delete
    sh("input text " + value.replace(" ", "%s"))
    time.sleep(0.5)


def hide_keyboard():
    if "mInputShown=true" in sh("dumpsys input_method"):
        sh("input keyevent 4")
        time.sleep(0.8)


def shot(out, name, height=None):
    """Saves the screen; with height, only its top part (cropped with ffmpeg)."""
    time.sleep(1.5)
    png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, check=True).stdout
    path = os.path.join(out, name)
    with open(path, "wb") as f:
        f.write(png)
    if height:
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", path, "-vf", f"crop=iw:{height}:0:0",
                        path + ".png"], check=True)
        os.replace(path + ".png", path)
    print("screenshot", name, os.path.getsize(path), "bytes")


def demo_status_bar():
    sh("settings put global sysui_demo_allowed 1")
    for extra in (
        "-e command enter",
        "-e command clock -e hhmm 1000",
        "-e command battery -e level 100 -e plugged false",
        "-e command network -e wifi show -e level 4 -e fully true",
        "-e command network -e mobile show -e datatype none -e level 4",
        "-e command notifications -e visible false",
    ):
        sh(f"am broadcast -a com.android.systemui.demo {extra}")


def main():
    apk, out = sys.argv[1], sys.argv[2]
    os.makedirs(out, exist_ok=True)
    adb("install", "-r", apk)
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    demo_status_bar()

    # first start: nothing set up yet, so the app asks where the music is
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    tap(text="On a server (S3 or WebDAV)", timeout=150)  # the first start can be slow on the emulator
    tap(rid="type_webdav")
    type_into("dav_url", EXAMPLE_URL)
    type_into("dav_user", "demo")
    type_into("dav_password", "example")
    hide_keyboard()
    shot(out, "3-settings.png")

    # the real test server, without authentication
    type_into("dav_url", SERVER, clear=True)
    hide_keyboard()
    tap(rid="save", scroll=True)

    find(text=ALBUM)
    shot(out, "1-library.png")

    tap(text=ALBUM)
    tap(text=TRACK)
    time.sleep(25)  # let the cover load and the progress bar move
    shot(out, "2-playing.png")

    # media controls in the notification shade, above the emulator's own notifications
    sh("cmd statusbar expand-notifications")
    time.sleep(2)
    shot(out, "4-notification.png", height=1000)
    sh("cmd statusbar collapse")
    time.sleep(2)

    # checks of 0.6.0, not used in the README: more controls, a download, the Downloaded view.
    # While the progress bar moves uiautomator cannot read the screen: pause first, by position
    # (pixel_6, 1080 × 2400: play/pause, then the handle of the player bar).
    sh("input tap 833 2165")
    time.sleep(2)
    sh("input tap 540 2076")
    find(rid="shuffle")
    tap(rid="repeat")
    time.sleep(2)
    shot(out, "5-expanded.png")
    x, y = find(text="01 - ")
    sh(f"input swipe {x} {y} {x} {y} 900")  # press and hold
    tap(text="Download", exact=True)
    # no folder yet: Xena asks where to put the downloads, the system picker opens on Music
    tap(text="Choose the folder", exact=True)
    tap(text="Use this folder", exact=True)
    tap(text="Allow", exact=True)
    find(text="✓", timeout=60)
    shot(out, "6-downloaded-mark.png")

    # ⋮ → Downloads folder shows where they go
    tap(rid="menu")
    tap(text="Downloads folder", exact=True)
    find(text="Music/Xena")
    tap(text="Close", exact=True)

    # the Phone view has its own folder: chosen now, Music again, so the download shows there
    tap(text="Phone", exact=True)
    tap(text="Use this folder", exact=True)
    tap_if("Allow")
    tap(text="Xena", exact=True)
    tap(text="cloud.example.com", exact=True)
    tap(text=ALBUM, exact=True)
    tap(text="01 - ")
    time.sleep(6)
    shot(out, "7-phone-view.png")

    # Xena closed and opened again: paused on the last track
    sh(f"am force-stop {PKG}")
    time.sleep(2)
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    end = time.time() + 40
    while True:
        root = dump()
        node = None if root is None else next(
            (n for n in root.iter("node") if n.get("resource-id") == f"{PKG}:id/now_playing"), None)
        if node is not None and "Lantern" in (node.get("text") or ""):
            break
        if time.time() > end:
            raise SystemExit("the last track is not shown after a restart")
        time.sleep(1)
    shot(out, "8-restored.png")
    formats(out)


def tap_if(text, timeout=8):
    """Taps a button that Android may or may not show."""
    try:
        tap(text=text, exact=True, timeout=timeout)
    except SystemExit:
        pass


def node_text(rid):
    root = dump()
    if root is None:
        return None
    for n in root.iter("node"):
        if n.get("resource-id") == f"{PKG}:id/{rid}":
            return n.get("text") or ""
    return None


def formats(out):
    """AIFF and WavPack, read by Xena's own extractors: each track must play and its time advance."""
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", "Formats")
    os.makedirs(lib, exist_ok=True)
    tracks = [
        ("1 - AIFF 16 bit.aiff", ["-c:a", "pcm_s16be"]),
        ("2 - AIFF 24 bit.aiff", ["-c:a", "pcm_s24be"]),
        ("3 - AIFF-C float.aifc", ["-c:a", "pcm_f32be"]),
        ("4 - AIFF-C sowt.aifc", ["-c:a", "pcm_s16le"]),
        ("5 - WavPack 16 bit.wv", ["-c:a", "wavpack", "-sample_fmt", "s16p"]),
        ("6 - WavPack float.wv", ["-c:a", "wavpack", "-sample_fmt", "fltp"]),
    ]
    for name, codec in tracks:
        fmt = ["-f", "aiff"] if ".aif" in name else []
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "sine=f=330:d=30",
                        "-ac", "2", "-ar", "44100", *codec, *fmt, os.path.join(lib, name)], check=True)
    tap(text="Server", exact=True)
    tap(text="cloud.example.com", exact=True)  # breadcrumb: the root of the server
    tap(text="Formats", exact=True)
    tap(text="1 - AIFF")
    for i, (name, _) in enumerate(tracks):
        time.sleep(9)
        sh("input keyevent KEYCODE_MEDIA_PAUSE")
        time.sleep(2)
        title, position = node_text("now_playing"), node_text("time_position")
        print(f"{name}: title={title!r} position={position!r}")
        if not title or title not in name or not position or position < "0:05":
            shot(out, f"9-format-fail-{i + 1}.png")
            raise SystemExit(f"{name} does not play")
        shot(out, f"9-format-{i + 1}.png")
        sh("input keyevent KEYCODE_MEDIA_NEXT")
        sh("input keyevent KEYCODE_MEDIA_PLAY")


if __name__ == "__main__":
    main()
