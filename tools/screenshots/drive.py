#!/usr/bin/env python3
# Xena: Android music player for S3 and WebDAV.
# Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
"""Drives Xena on an emulator and takes the README screenshots (see prepare.sh).

    python3 drive.py <debug APK> <output folder>

Clean status bar (demo mode), settings filled in with example values, then the real
test server, the library, an album playing and the media controls in the notification shade.
"""
import math
import os
import re
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET

# The application ID (the installed package) and the namespace (the package of the classes) differ:
# both are read from the Gradle file.
GRADLE = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "../../app/build.gradle.kts"), encoding="utf-8").read()
PKG = re.search(r'applicationId = "([^"]+)"', GRADLE).group(1)
MAIN_ACTIVITY = re.search(r'namespace = "([^"]+)"', GRADLE).group(1) + ".ui.MainActivity"
SERVER = "https://cloud.example.com:8443/"
EXAMPLE_URL = "https://cloud.example.com/music/"
ALBUM = "Elm Quartet - Night Studies"
TRACK = "Glass Garden"
PI = "https://pi.example.com:8444/"  # self-signed certificate (prepare.sh)
PI_CHANGED = "https://pi.example.com:8445/"  # the same host name, another self-signed certificate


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
    sh("settings put secure immersive_mode_confirmations confirmed")  # no explanation over the full screen
    sh("settings put global hide_error_dialogs 1")  # the emulator's launcher sometimes hangs: no window about it
    demo_status_bar()

    # first start: nothing set up yet, so the app asks where the music is
    sh(f"am start -W -n {PKG}/{MAIN_ACTIVITY}")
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

    info(out)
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
    queue(out)
    search(out)
    headphones(out)
    analyzer(out)
    tap(rid="menu")  # ⋮ → About: version, credits, author, license
    tap(text="About", exact=True)
    find(text="Designed and built")
    shot(out, "13-about.png")
    tap(text="Close", exact=True)
    x, y = find(text="01 - ")
    sh(f"input swipe {x} {y} {x} {y} 900")  # press and hold
    tap(text="Download", exact=True)
    # no folder yet: Xena asks where to put the downloads, the system picker opens on Music
    tap(text="Choose the folder", exact=True)
    tap(text="Use this folder", exact=True)
    tap(text="Allow", exact=True)
    find(text="✓", timeout=60)
    shot(out, "6-downloaded-mark.png")

    # ⋮ → Settings shows where they go, in its own section
    tap(rid="menu")
    tap(text="Settings", exact=True)
    find(text="Downloads folder")
    if node_text("downloads_value") != "Music/Xena":
        raise SystemExit(f"the downloads folder is not shown: {node_text('downloads_value')!r}")
    sh("input keyevent KEYCODE_BACK")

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
    sh(f"am start -W -n {PKG}/{MAIN_ACTIVITY}")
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
    gapless(out)
    personal_cert(out)
    measures(out)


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
    """AIFF and WavPack, read by Xena's own extractors: each track must play and its time advance;
    the WavPack float and 32-bit files must reach the output as such, on the floating point path."""
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", "Formats")
    os.makedirs(lib, exist_ok=True)
    tracks = [
        ("1 - AIFF 16 bit.aiff", ["-c:a", "pcm_s16be"]),
        ("2 - AIFF 24 bit.aiff", ["-c:a", "pcm_s24be"]),
        ("3 - AIFF-C float.aifc", ["-c:a", "pcm_f32be"]),
        ("4 - AIFF-C sowt.aifc", ["-c:a", "pcm_s16le"]),
        ("5 - WavPack 16 bit.wv", ["-c:a", "wavpack", "-sample_fmt", "s16p"]),
        ("6 - WavPack float.wv", ["-c:a", "wavpack", "-sample_fmt", "fltp"]),
        ("7 - WavPack 32 bit.wv", ["-c:a", "wavpack", "-sample_fmt", "s32p"]),
    ]
    encodings = {"6 - WavPack float.wv": 4, "7 - WavPack 32 bit.wv": 22}  # C.ENCODING_PCM_FLOAT, _32BIT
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
        paths = re.findall(r"path (.*)", adb("logcat", "-d", "-s", "XenaLevel:*", check=False))
        print(f"{name}: output path {paths[-1] if paths else None}")
        if name in encodings and (not paths or not paths[-1].startswith(f"float from encoding {encodings[name]},")):
            raise SystemExit(f"{name} does not reach the output at its own resolution")
        shot(out, f"9-format-{i + 1}.png")
        sh("input keyevent KEYCODE_MEDIA_NEXT")
        sh("input keyevent KEYCODE_MEDIA_PLAY")


def ffmpeg_stats(path):
    """The statistics of a file according to ffmpeg: the reference for those of Xena."""
    r = subprocess.run(["ffmpeg", "-hide_banner", "-nostats", "-i", path, "-map", "0:a", "-af",
                        "ebur128=peak=true:framelog=verbose:metadata=1,ametadata=print:file=-,astats=measure_perchannel=none",
                        "-f", "null", "-"], capture_output=True, text=True, check=True)
    def top(key):
        return max(float(v) for v in re.findall(rf"lavfi\.r128\.{key}=(-?[\d.]+)", r.stdout))
    summary = r.stderr[r.stderr.rindex("Summary:"):]
    return {
        "True peak": float(re.search(r"Peak:\s+(-?[\d.]+) dBFS", summary)[1]),
        "RMS": float(re.search(r"RMS level dB: (-?[\d.]+)", r.stderr)[1]),
        "LUFS-M (maximum)": top("M"),
        "LUFS-S (maximum)": top("S"),
        "LUFS-I": float(re.search(r"I:\s+(-?[\d.]+) LUFS", summary)[1]),
        "LRA": float(re.search(r"LRA:\s+(-?[\d.]+) LU", summary)[1]),
    }


def info_rows():
    """The lines of the info popup on screen: name → value."""
    root = dump()
    if root is None:
        return {}
    texts = [(n.get("resource-id", "").rsplit("/", 1)[-1], n.get("text") or "") for n in root.iter("node")]
    texts = [t for t in texts if t[0] in ("info_label", "info_value")]
    return {a[1]: b[1] for a, b in zip(texts, texts[1:]) if a[0] == "info_label" and b[0] == "info_value"}


def info(out):
    """0.9.0: press and hold a track → Info → Calculate statistics, compared with ffmpeg."""
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", "Info")
    os.makedirs(lib, exist_ok=True)
    # noise whose level changes, with the right channel lower than the left one
    noise = ("anoisesrc=c=pink:r={r}:a=0.7:d=40:seed=7,volume='if(lt(t,12),0.15,if(lt(t,28),0.8,0.35))':eval=frame,"
             "pan=stereo|c0=c0|c1=0.6*c0")
    tags = ["-metadata", "title=Level test", "-metadata", "artist=Elm Quartet", "-metadata", "date=2025"]
    cases = [  # name, sample rate, codec, (rate, depth) to find in the popup
        ("1 - WAV 24.wav", 48000, ["-c:a", "pcm_s24le"], ("48 kHz", "24 bits")),
        ("2 - FLAC 24.flac", 96000, ["-c:a", "flac", "-sample_fmt", "s32"], ("96 kHz", "24 bits")),
        ("3 - MP3.mp3", 44100, ["-c:a", "libmp3lame", "-b:a", "320k"], ("44.1 kHz", "None (lossy format)")),
        ("4 - AAC.m4a", 44100, ["-c:a", "aac", "-b:a", "256k"], ("44.1 kHz", "None (lossy format)")),
        ("5 - Opus.opus", 48000, ["-c:a", "libopus", "-b:a", "192k"], ("48 kHz", "None (lossy format)")),
        ("6 - Vorbis.ogg", 44100, ["-c:a", "libvorbis", "-q:a", "8"], ("44.1 kHz", "None (lossy format)")),
        ("7 - AIFF 24.aiff", 44100, ["-c:a", "pcm_s24be", "-write_id3v2", "1"], ("44.1 kHz", "24 bits")),
        ("8 - WavPack 16.wv", 44100, ["-c:a", "wavpack", "-sample_fmt", "s16p"], ("44.1 kHz", "16 bits")),
        ("9 - MP3 CBR cover.mp3", 44100, ["-c:a", "libmp3lame", "-b:a", "128k"], ("44.1 kHz", "None (lossy format)")),
        ("10 - MP3 VBR cover.mp3", 44100, ["-c:a", "libmp3lame", "-q:a", "2"], ("44.1 kHz", "None (lossy format)")),
    ]
    cover = os.path.join(os.environ["RUNNER_TEMP"], "shots", "cover_noise.png")  # large: about 1 MB
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "nullsrc=s=600x600,geq=random(1)*255:128:128",
                    "-frames:v", "1", "-pix_fmt", "rgb24", cover], check=True)
    for name, rate, codec, _ in cases:
        picture = ["-i", cover, "-map", "0", "-map", "1", "-c:v", "copy"] if "cover" in name else []
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", noise.format(r=rate), *picture, *tags, *codec,
                        os.path.join(lib, name)], check=True)
    tap(rid="menu")
    tap(text="Refresh", exact=True)
    tap(text="Info", exact=True)  # the folder
    wait_for(lambda: [t for t, _ in nodes("duration")] == ["0:40"] * len(cases), "durations in the list", 60)
    shot(out, "16-durations.png")
    wrong = []
    for name, _, _, (rate, depth) in cases:
        x, y = find(text=name.rsplit(".", 1)[0])
        sh(f"input swipe {x} {y} {x} {y} 900")  # press and hold
        tap(text="Info", exact=True)
        find(rid="info_calculate")
        rows = info_rows()
        print(name, rows)
        expected = {"File name": name, "Duration": "0:40", "Sample rate": rate, "Bit depth": depth,
                    "Title": "Level test", "Artist": "Elm Quartet", "Date": "2025"}
        wrong += [f"{name}: {k} is {rows.get(k)!r}, not {v!r}" for k, v in expected.items() if rows.get(k) != v]
        n = name.split(" ")[0]
        shot(out, f"14-info-{n}.png")
        # the bitrate of the audio alone, from the sizes of its packets
        sizes = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a", "-show_entries", "packet=size", "-of", "csv=p=0",
                                os.path.join(lib, name)], capture_output=True, text=True, check=True).stdout
        kbps = sum(int(v.strip(",")) for v in sizes.split()) * 8 / 40 / 1000
        shown = rows.get("Format", "").replace("\u00a0", " ")
        mine = re.search(r"(\d+) kbps", shown)
        print(f"    bitrate: {shown!r}, ffprobe {kbps:.1f}")
        if not mine or abs(int(mine[1]) - kbps) > max(2, kbps * 0.01) or ("(VBR)" in shown) != ("VBR" in name):
            wrong.append(f"{name}: format is {shown!r}, ffprobe says {kbps:.1f} kbps")
        start = time.time()
        tap(rid="info_calculate")
        find(text="LUFS-I", timeout=120)
        rows = info_rows()
        print(f"{name}: {time.time() - start:.1f} s", rows)
        shot(out, f"14-info-{n}-stats.png")
        for k, v in ffmpeg_stats(os.path.join(lib, name)).items():
            mine = float(rows.get(k, "nan").split(" ")[0].replace("−", "-"))
            print(f"    {k}: Xena {mine}, ffmpeg {v}")
            if not abs(mine - v) <= (0.3 if k == "True peak" else 0.15):
                wrong.append(f"{name}: {k} is {mine}, ffmpeg says {v}")
        tap(text="Close", exact=True)
    if wrong:
        raise SystemExit("info:\n" + "\n".join(wrong))
    tap(text="cloud.example.com", exact=True)  # back to the root
    statistics_picture(out)


def statistics_picture(out):
    """The README picture of the statistics: an invented master, noise at the levels of a real one."""
    folder = "Elm Quartet - Masters"
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", folder)
    os.makedirs(lib, exist_ok=True)
    for n, title in enumerate(("Lantern", "Slow Tide", "Glass Garden", "Northern Window"), 1):
        seconds = 219 if n == 3 else 60
        top = (0.5, 0.75, 1, 0.9)[n - 1]
        a, b, c = (round(seconds * part) for part in (0.22, 0.4, 0.5))
        level = f"volume='{top}*if(lt(t,{a}),0.45,if(lt(t,{b}),0.9,if(lt(t,{c}),0.6,1)))':eval=frame"
        noise = (f"anoisesrc=c=pink:r=48000:a=1:d={seconds}:seed={n}[a];anoisesrc=c=pink:r=48000:a=1:d={seconds}:seed={n + 9}[b];"
                 f"[a][b]amerge=inputs=2,volume=1.1,{level},alimiter=limit=0.8:level=false")
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", noise, "-c:a", "flac", "-sample_fmt", "s32",
                        "-bitexact", "-metadata", f"title={title}", "-metadata", "artist=Elm Quartet", "-metadata", "album=Night Studies",
                        "-metadata", f"track={n}", "-metadata", "date=2026", "-metadata", "genre=Chamber",
                        os.path.join(lib, f"{n:02d} - {title}.flac")], check=True)
    tap(rid="menu")
    tap(text="Refresh", exact=True)
    tap(text=folder, exact=True)
    x, y = find(text="03 - Glass Garden")
    sh(f"input swipe {x} {y} {x} {y} 900")
    tap(text="Info", exact=True)
    start = time.time()
    tap(rid="info_calculate")
    find(text="LUFS-I", timeout=240)
    print(f"statistics of 3:39 at 48 kHz: {time.time() - start:.1f} s", info_rows())
    shot(out, "6-statistics.png")
    # 0.12.0: a tap in the middle of the loudness graph plays the track from there
    root = dump()
    box = next(n for n in root.iter("node") if n.get("content-desc") == "Loudness along the track").get("bounds")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", box))
    sh(f"input tap {(x1 + 26 * 420 / 160 + x2) / 2:.0f} {(y1 + y2) // 2}")
    time.sleep(8)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    positions = [int(p) for p in re.findall(r"state=PlaybackState \{state=\w+(?:\(\d\))?, position=(\d+)", sh("dumpsys media_session"))]
    print("played from the graph, ms:", positions)
    if not any(109_000 <= p <= 125_000 for p in positions):
        raise SystemExit("the graph does not play from the point touched")
    tap(text="Close", exact=True)
    folder_statistics(out, lib)
    tap(text="cloud.example.com", exact=True)


def folder_rows():
    """The lines of the statistics of a folder on screen: track → (LUFS-I, true peak, LRA)."""
    columns = [nodes(rid) for rid in ("stats_name", "stats_loudness", "stats_peak", "stats_range")]
    return {name: tuple(c[i][0] for c in columns[1:]) for i, (name, _) in enumerate(columns[0])}


def folder_statistics(out, lib):
    """0.10.0: the statistics of the folder on screen, kept between one opening and the next; the CSV."""
    def opened(count):
        tap(rid="menu")
        tap(text="Statistics of this folder", exact=True)
        find(text=f"Tracks measured: {count} of 4")
    opened(1)  # the one measured in its info
    shot(out, "15-folder-start.png")
    tap(text="Calculate", exact=True)
    find(text="Tracks measured: 4 of 4", timeout=240)
    shot(out, "7-folder-statistics.png")
    rows = folder_rows()
    print("folder statistics:", rows)
    files = sorted(os.listdir(lib))
    for f in files:
        ref = ffmpeg_stats(os.path.join(lib, f))
        mine = [float(v.replace("−", "-")) for v in rows[f[:-5]]]
        print(f"    {f}: Xena {mine}, ffmpeg {ref['LUFS-I']} {ref['True peak']} {ref['LRA']}")
        if abs(mine[0] - ref["LUFS-I"]) > 0.15 or abs(mine[1] - ref["True peak"]) > 0.3 or abs(mine[2] - ref["LRA"]) > 0.15:
            raise SystemExit("folder statistics differ from ffmpeg")
    # the CSV goes where the system picker says
    tap(text="Export CSV", exact=True)
    tap(text="Save", exact=True)
    find(text="Tracks measured: 4 of 4")
    def saved():
        return sh("find /sdcard/ -name '*loudness.csv' 2>/dev/null; true").strip().splitlines()  # with the slash: it is a link
    copy = os.path.join(out, "loudness.csv")
    def pulled():
        for path in saved():
            r = subprocess.run(["adb", "pull", path, copy], capture_output=True, text=True)
            print(path, (r.stdout + r.stderr).strip())
        return os.path.exists(copy) and os.path.getsize(copy) > 0
    wait_for(pulled, "the CSV is saved")
    with open(copy, encoding="utf-8-sig", newline="") as f:
        csv = f.read()
    print(csv)
    if csv.count("\n") != 5 or '"03 - Glass Garden.flac",219.0,' not in csv:
        raise SystemExit("wrong CSV")
    # a tap on a track opens its info, with the saved statistics
    tap(text="01 - Lantern", exact=True)
    find(text="Streaming (−14 LUFS)")
    shot(out, "15-info-saved.png")
    tap(text="Close", exact=True)
    find(text="Tracks measured: 4 of 4")
    tap(text="Close", exact=True)
    # a file exported again: same name, same size, another date → its old values are not used
    os.utime(os.path.join(lib, files[0]), (time.time(), time.time() - 7200))
    time.sleep(3)
    tap(rid="menu")
    tap(text="Refresh", exact=True)
    time.sleep(2)
    opened(3)
    tap(text="Close", exact=True)


def nodes(rid):
    """(text, centre) of every node with that id, top to bottom."""
    root = dump()
    if root is None:
        return []
    found = [(n.get("text") or "", center(n)) for n in root.iter("node") if n.get("resource-id") == f"{PKG}:id/{rid}"]
    return sorted(found, key=lambda t: t[1][1])


def wait_for(check, what, timeout=20):
    end = time.time() + timeout
    while time.time() < end:
        if check():
            return
        time.sleep(1)
    subprocess.run(["adb", "shell", "screencap -p /sdcard/fail.png"], check=False)
    subprocess.run(["adb", "pull", "/sdcard/fail.png", "screenshots/fail.png"], check=False)
    raise SystemExit("failed: " + what)


def queue(out):
    """0.7.0: the queue of the album playing (paused): remove a track by swiping, move one by dragging."""
    tap(rid="queue")
    find(text="Queue · 6 tracks")
    shot(out, "10-queue.png")
    rows = nodes("queue_name")
    print("queue:", [t for t, _ in rows])
    (x, y) = next(c for t, c in rows if "Slow Tide" in t)
    # sideways: out of the queue; every step is sent, as «input swipe» on a slow emulator may send only the two ends
    steps = [f"input motionevent MOVE {250 + 750 * k // 8} {y}" for k in range(1, 9)]
    for attempt in range(1, 4):
        sh("; ".join([f"input motionevent DOWN 250 {y}", *steps, f"input motionevent UP 1000 {y}"]))
        time.sleep(1.5)
        if len(nodes("queue_name")) == 5:
            break
    print("track swiped out of the queue, tries:", attempt)
    find(text="Queue · 5 tracks")
    rows = nodes("queue_name")
    if any("Slow Tide" in t for t, _ in rows):
        raise SystemExit("the swiped track is still in the queue")
    # drag the last track by its handle to the top
    handles = nodes("handle")
    hx, hy = handles[-1][1]
    top = rows[0][1][1]
    sh(f"input swipe {hx} {hy} {hx} {top - 40} 2500")
    time.sleep(1.5)
    order = [t for t, _ in nodes("queue_name")]
    print("queue after the move:", order)
    if not order or "Coda" not in order[0]:
        shot(out, "10-queue-fail.png")
        raise SystemExit("the dragged track did not move to the top")
    shot(out, "10-queue-moved.png")
    tap(text="Close", exact=True)


def search(out):
    """
    0.7.0: the magnifier filters the folder on screen, accents and case ignored. 0.13.0: also in its
    subfolders, with the folder of each result below its name; a track found there plays with its album.
    """
    tap(rid="search")
    sh("input text GLASS")
    time.sleep(1)
    hide_keyboard()
    wait_for(lambda: [t for t, _ in nodes("name")] == ["03 - Glass Garden"], "search for «glass»")
    tap(rid="search_close")
    wait_for(lambda: len(nodes("name")) >= 4, "the whole folder after closing the search")
    # from the top of the server: a folder and a track of another album
    tap(text="cloud.example.com", exact=True)
    find(text=ALBUM)
    tap(rid="search")
    sh("input text night")
    time.sleep(1)
    hide_keyboard()
    wait_for(lambda: {ALBUM, "04 - Night Market"} <= {t for t, _ in nodes("name")}, "search for «night» in the subfolders")
    print("search in the subfolders:", [t for t, _ in nodes("name")], [t for t, _ in nodes("path")])
    if "Harbour Lights - Field Recordings" not in [t for t, _ in nodes("path")]:
        raise SystemExit("the folder of a result is not shown")
    shot(out, "11-search.png")
    tap(rid="search_close")
    tap(rid="search")
    sh("input text glass")
    time.sleep(1)
    hide_keyboard()
    # the statistics test made «Elm Quartet - Masters», with a Glass Garden too: the one of ALBUM
    wait_for(lambda: ALBUM in [t for t, _ in nodes("path")], "Glass Garden of the album among the results")
    below = next(c for t, c in nodes("path") if t == ALBUM)
    x, y = max((c for t, c in nodes("name") if t == "03 - Glass Garden" and c[1] < below[1]), key=lambda c: c[1])
    sh(f"input tap {x} {y}")
    time.sleep(4)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")  # the moving bar would hide the screen from uiautomator
    time.sleep(2)
    wait_for(lambda: node_text("title") == ALBUM and "Glass Garden" in (node_text("now_playing") or ""),
             "a track found in a subfolder plays in its album")
    print("search: played from the subfolder in", node_text("title"))


def headphones(out):
    """0.7.0: the headphones next to Server and Phone switch the correction off and back on."""
    def desc():
        root = dump()
        n = None if root is None else next(
            (n for n in root.iter("node") if n.get("resource-id") == f"{PKG}:id/eq_toggle"), None)
        return "" if n is None else n.get("content-desc") or ""
    tap(rid="eq_toggle")  # no profile yet: the list of the models opens
    tap(text="Search model or source")
    sh("input text " + "hd 600 oratory".replace(" ", "%s"))
    hide_keyboard()
    tap(text="oratory1990", timeout=90)  # needs the AutoEq list from GitHub
    wait_for(lambda: "correction on" in desc(), "correction on after choosing a model", 60)
    tap(rid="eq_toggle")
    wait_for(lambda: "correction off" in desc(), "correction off after a tap")
    shot(out, "12-eq-off.png", height=400)
    tap(rid="eq_toggle")
    wait_for(lambda: "correction on" in desc() and "HD 600" in desc(), "the same model on again")
    shot(out, "12-eq-on.png", height=400)
    print("headphones:", desc())


def levels():
    """Median level of each channel after the headphone correction, from the debug log (GapProbe)."""
    log = adb("logcat", "-d", "-s", "XenaLevel:*", check=False)
    rows = [[float(v) for v in m.split()] for m in re.findall(r"level ((?:-?[\d.]+ ?)+)", log)]
    rows = [r for r in rows if len(r) == 2 and r[0] > -60][1:]  # the first may hold the start
    if len(rows) < 3:
        raise SystemExit(f"no level in the log: {log[-500:]}")
    return [sorted(r[c] for r in rows)[len(rows) // 2] for c in (0, 1)]


def eq_level(left_on, right_on):
    """
    The correction really changes the sound: the 1 kHz tone, measured after it, must change by the
    preamp plus the gain of the HD 600 curve at 1 kHz, computed here from the profile as AutoEq does.
    """
    paths = re.findall(r"path (.*)", adb("logcat", "-d", "-s", "XenaLevel:*", check=False))
    print("output path of the tone (FLAC, 24 bits):", paths[-1] if paths else None)
    if not paths or not paths[-1].startswith("float"):
        raise SystemExit("the lossless file does not take the floating point path")
    tap(rid="eq_toggle")  # off
    adb("logcat", "-c", check=False)
    sh("input keyevent KEYCODE_MEDIA_PLAY")
    time.sleep(4)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(1)
    left_off, right_off = levels()
    tap(rid="eq_toggle")  # on again, for the analyzer
    url = ("https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results/oratory1990/over-ear/"
           "Sennheiser%20HD%20600/Sennheiser%20HD%20600%20ParametricEQ.txt")
    text = urllib.request.urlopen(url, timeout=30).read().decode()
    expected = float(re.search(r"Preamp: (-?[\d.]+) dB", text)[1])
    for kind, fc, gain, q in re.findall(r"ON (PK|LSC|HSC) Fc ([\d.]+) Hz Gain (-?[\d.]+) dB Q ([\d.]+)", text):
        expected += rbj_gain(kind, float(fc), float(gain), float(q), 1000.0, 48000.0)
    print(f"correction at 1 kHz: left {left_on - left_off:+.2f} dB, right {right_on - right_off:+.2f} dB, "
          f"expected {expected:+.2f} dB (off: {left_off:.2f} {right_off:.2f} dBFS)")
    # without correction the levels are those of the file: −12 and −18 dBFS peak, 3 dB less as RMS
    if abs(left_off + 15.05) > 0.3 or abs(right_off + 21.07) > 0.3:
        raise SystemExit("wrong level without correction")
    if abs(left_on - left_off - expected) > 0.3 or abs(right_on - right_off - expected) > 0.3:
        raise SystemExit("the correction is not applied as AutoEq says")


def rbj_gain(kind, fc, gain, q, f, fs):
    """Gain in dB at f of a filter of the Audio EQ Cookbook, as in AutoEq's peq.py."""
    a = 10 ** (gain / 40)
    w0 = 2 * math.pi * fc / fs
    c, alpha = math.cos(w0), math.sin(w0) / (2 * q)
    k = 2 * math.sqrt(a) * alpha
    if kind == "PK":
        b, d = (1 + alpha * a, -2 * c, 1 - alpha * a), (1 + alpha / a, -2 * c, 1 - alpha / a)
    elif kind == "LSC":
        b = (a * ((a + 1) - (a - 1) * c + k), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - k))
        d = ((a + 1) + (a - 1) * c + k, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - k)
    else:
        b = (a * ((a + 1) + (a - 1) * c + k), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - k))
        d = ((a + 1) - (a - 1) * c + k, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - k)
    z = complex(math.cos(-2 * math.pi * f / fs), math.sin(-2 * math.pi * f / fs))
    return 20 * math.log10(abs((b[0] + b[1] * z + b[2] * z * z) / (d[0] + d[1] * z + d[2] * z * z)))


def analyzer(out):
    """
    0.11.0: the pages of the analyzer. First a tone of known level, with the headphone correction
    on: the values must be those of the file. Then the images, with something like music.
    """
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", "Analyzer")
    os.makedirs(lib, exist_ok=True)
    # 1 kHz at −12 dBFS on the left, the same at −18 dBFS and upside down on the right
    tone = "aevalsrc=exprs='0.25*sin(2*PI*1000*t)|-0.125*sin(2*PI*1000*t)':s=48000:d=180"
    notes = "+".join(f"{a}*sin(2*PI*{f}*t)*(0.6+0.4*sin(2*PI*t*{w}))" for f, a, w in (
        (55, 0.2, 2), (110, 0.09, 2), (220, 0.05, 1), (277.18, 0.04, 0.7), (329.63, 0.04, 0.9), (440, 0.03, 1.3), (880, 0.015, 1.7)))
    noise = [f"anoisesrc=c=pink:r=48000:a={a}:d=180:seed={n}[n{n}]" for n, a in ((1, 0.25), (2, 0.16), (3, 0.16))]
    music = (f"aevalsrc='{notes}':s=48000:d=180[m];" + ";".join(noise) +
             ";[m][n1][n2][n3]amerge=inputs=4,pan=stereo|c0=c0+c1+c2|c1=0.9*c0+c1+c3,alimiter=limit=0.9:level=false")
    for name, source in (("01 - Tone.flac", tone), ("02 - Glass Garden.flac", music)):
        subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", source, "-c:a", "flac", "-sample_fmt", "s32",
                        os.path.join(lib, name)], check=True)
    tap(text="cloud.example.com", exact=True)
    tap(rid="menu")
    tap(text="Refresh", exact=True)
    tap(text="Analyzer", exact=True)
    adb("logcat", "-c", check=False)
    tap(text="01 - Tone")
    time.sleep(4)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(1)
    eq_level(*levels())
    tap(rid="open_analyzer")
    sh("input keyevent KEYCODE_MEDIA_PLAY")
    time.sleep(6)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(1)

    def choose(old, new):
        tap(text=old, exact=True)
        tap(text=new, exact=True)

    def swipe(title, back=False, wide=False):
        """
        To the next page, whose title is expected. «input swipe» on a slow emulator may send only
        the two ends of the movement: here every step is sent, and the tries are counted.
        """
        a, b, y = (2040, 360, 540) if wide else (918, 162, 1200)
        if back:
            a, b = b, a
        steps = [f"input motionevent MOVE {a + (b - a) * k // 8} {y}" for k in range(1, 9)]
        for attempt in range(1, 4):
            sh("; ".join([f"input motionevent DOWN {a} {y}", *steps, f"input motionevent UP {b} {y}"]))
            time.sleep(1.5)
            paused = node_text("analyzer_title") is not None  # None: the screen is moving, it cannot be read
            if not paused or (node_text("analyzer_reading") or "").startswith(title):
                print(f"analyzer: to {title}, tries: {attempt}" + ("" if paused else " (not checked)"))
                return
        shot(out, "17-analyzer-fail.png")
        raise SystemExit(f"cannot reach the page {title}")

    def number(text):
        return float(text.replace("−", "-"))

    # a finger held at 1 kHz: frequency, note, levels
    choose("1/6 octave", "Raw")
    tap(text="4.5 dB/octave", exact=True)
    find(text="Slope", exact=True)  # the first line of the menu
    shot(out, "17-analyzer-menu.png")
    tap(text="0 dB/octave", exact=True)
    root = dump()
    box = next(n for n in root.iter("node") if n.get("content-desc") == "Spectrum").get("bounds")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", box))
    d = 420 / 160
    x = x1 + 30 * d + (x2 - x1 - 38 * d) * math.log(1000 / 20) / math.log(1000)
    y = (y1 + y2) // 2
    sh(f"input motionevent DOWN {x:.0f} {y}")
    time.sleep(1.5)
    reading = node_text("analyzer_reading")
    shot(out, "17-analyzer-finger.png")
    sh(f"input motionevent UP {x:.0f} {y}")
    print("analyzer, finger:", reading)
    m = re.search(r"Peak (\S+) dB · RMS (\S+) dB", reading or "")
    # half the sum of the two powers: −14.1 dB
    if not m or "B5" not in reading or abs(number(m[1]) + 14.1) > 1.5 or abs(number(m[2]) + 14.1) > 1.5:
        raise SystemExit("wrong spectrum")
    for page in ("Phase correlation", "Goniometer", "Stereo scope"):
        swipe(page)
        reading = node_text("analyzer_reading")
        print("analyzer:", reading)
        if reading != f"{page} · −1.00":
            raise SystemExit(f"wrong {page}")
    swipe("Highest true peak")
    reading = node_text("analyzer_reading")
    print("analyzer:", reading)
    if reading != "Highest true peak: L −12.0 · R −18.1 dBTP":
        raise SystemExit("wrong peak meter")
    tap(text="Reset", exact=True)
    swipe("LUFS-I")
    reading = node_text("analyzer_reading")
    print("analyzer:", reading)
    # the powers of the two channels together, at 1 kHz: −14.1 LUFS
    if not (reading or "").startswith("LUFS-I −14.1 · measured for 0:0"):
        raise SystemExit("wrong loudness")
    for page in ("Highest true peak", "Stereo scope", "Goniometer", "Phase correlation", "Spectrum"):
        swipe(page, back=True)
    choose("Raw", "1/6 octave")
    choose("0 dB/octave", "4.5 dB/octave")

    # the images: each page after some seconds of music, then turned while paused
    sh("input keyevent KEYCODE_MEDIA_NEXT")
    pages = (("Spectrum", "8-spectrum.png"), ("Phase correlation", "9-correlation.png"), ("Goniometer", "10-goniometer.png"),
             ("Stereo scope", "11-stereo-scope.png"), ("Highest true peak", "12-peak-meter.png"),
             ("LUFS-I", "13-loudness.png"))
    for k, (page, name) in enumerate(pages):
        if k:
            swipe(page)
        sh("input keyevent KEYCODE_MEDIA_PLAY")
        time.sleep(6)
        if k in (0, 2):
            print(sh(f"top -b -n 1 -o %CPU,ARGS | grep {PKG} | head -2"))
        shot(out, name)
        sh("input keyevent KEYCODE_MEDIA_PAUSE")
        time.sleep(1)
    tap(rid="analyzer_rotate")
    time.sleep(3)
    shot(out, "17-analyzer-wide-6.png")
    if not (node_text("analyzer_reading") or "").startswith("LUFS-I"):
        raise SystemExit("another page after turning the phone")
    for k in (4, 3, 2, 1, 0):
        swipe(pages[k][0], back=True, wide=True)
        shot(out, f"17-analyzer-wide-{k + 1}.png")
    tap(rid="analyzer_rotate")
    time.sleep(3)
    tap(rid="analyzer_close")
    tap(text="cloud.example.com", exact=True)
    tap(text=ALBUM)


def gapless(out):
    """
    0.7.0: a continuous tone cut into three files per format, played from the server. Between
    the files of one format there must be no silence (GapProbe, debug builds) and no underrun.
    """
    lib = os.path.join(os.environ["RUNNER_TEMP"], "shots", "lib", "Gapless")
    os.makedirs(lib, exist_ok=True)
    full = os.path.join(os.environ["RUNNER_TEMP"], "shots", "tone.wav")
    rate, seconds = 44100, 5
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", f"sine=f=440:d={3 * seconds}:sample_rate={rate}",
                    "-ac", "2", "-c:a", "pcm_s16le", full], check=True)
    kinds = [
        ("WAV", "wav", ["-c:a", "pcm_s16le"]),
        ("FLAC", "flac", ["-c:a", "flac"]),
        ("MP3", "mp3", ["-c:a", "libmp3lame", "-b:a", "192k"]),
        ("Vorbis", "ogg", ["-c:a", "libvorbis"]),
        ("Opus", "opus", ["-c:a", "libopus"]),
        ("AAC", "m4a", ["-c:a", "aac", "-b:a", "192k"]),
        ("AIFF", "aiff", ["-c:a", "pcm_s16be"]),
        ("WavPack", "wv", ["-c:a", "wavpack"]),
    ]
    n = 0
    made = []
    for label, ext, codec in kinds:
        for part in range(3):
            n += 1
            name = f"{n:02d} - {label} {part + 1}.{ext}"
            cut = f"atrim=start_sample={part * seconds * rate}:end_sample={(part + 1) * seconds * rate},asetpts=N/SR/TB"
            r = subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", full, "-af", cut, *codec,
                                os.path.join(lib, name)], capture_output=True, text=True)
            if r.returncode != 0:
                print("skipped", name, r.stderr.strip()[:200])
                continue
            made.append(name)
    print("gapless files:", made)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    tap(text="cloud.example.com", exact=True)
    tap(text="Gapless", exact=True)
    adb("logcat", "-c", check=False)
    tap(text="01 - WAV 1")
    time.sleep(len(made) * seconds + 20)
    log = adb("logcat", "-d", "-v", "time", "-s", "XenaGap:*", "EventLogger:*", check=False)
    with open(os.path.join(out, "gapless.log"), "w") as f:
        f.write(log)
    lines = log.splitlines()
    summary = {
        "transitions": [l for l in lines if "mediaItem [" in l],
        "silences": [l for l in lines if "XenaGap" in l],
        "underruns": [l for l in lines if "audioTrackUnderrun" in l],
        "audio tracks": [l for l in lines if "audioTrackInit" in l or "audioInputFormat" in l],
        "errors": [l for l in lines if "Error" in l or "error" in l],
    }
    for k, v in summary.items():
        print(f"gapless {k}: {len(v)}")
        for l in v:
            print("   ", l[:300])


def personal_cert(out):
    """
    0.8.0: a server with a self-signed certificate and no name in it. Refused with the switch off;
    with the switch on, Test the connection shows the certificate and, once trusted, connects. A
    different certificate on the same host is refused as changed. Then browsing and playback.
    """
    fingerprint = open(os.path.join(os.environ["RUNNER_TEMP"], "shots", "pi1.fingerprint")).read().strip()
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    tap(rid="menu")
    tap(text="Server connection", exact=True)
    type_into("dav_url", PI, clear=True)
    hide_keyboard()
    tap(rid="test", scroll=True)
    find(text="Secure connection with pi.example.com failed", scroll=True)
    shot(out, "14-cert-refused.png")
    tap(rid="cert_switch", scroll=True)
    tap(rid="test", scroll=True)
    find(text="Trust this certificate?")
    find(text=fingerprint)
    shot(out, "14-cert-dialog.png")
    tap(text="Trust", exact=True)
    find(text="Connection successful", scroll=True)
    shot(out, "14-cert-trusted.png")

    # the same host with another certificate: shown as changed, refused when not confirmed
    type_into("dav_url", PI_CHANGED, clear=True)
    hide_keyboard()
    tap(rid="test", scroll=True)
    find(text="The certificate of pi.example.com has changed")
    shot(out, "14-cert-changed.png")
    tap(text="Cancel", exact=True)
    find(text="has changed and is not trusted", scroll=True)

    # back to the first server, saved: browsing (OkHttp) and playback (OkHttp data source)
    type_into("dav_url", PI, clear=True)
    hide_keyboard()
    tap(rid="save", scroll=True)
    tap(text=ALBUM)
    tap(text=TRACK)
    time.sleep(12)
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(2)
    title, position = node_text("now_playing"), node_text("time_position")
    print(f"personal certificate: title={title!r} position={position!r}")
    if not title or TRACK not in title or not position or position < "0:05":
        shot(out, "14-cert-play-fail.png")
        raise SystemExit("the track of the server with the personal certificate does not play")
    shot(out, "14-cert-playing.png")


def measures(out):
    """
    0.13.0: the statistics and durations measured so far are in the database; the settings show
    how many and how much space, Export statistics writes them all in one CSV file and Clear
    statistics empties the database.
    """
    sh("input keyevent KEYCODE_MEDIA_PAUSE")
    time.sleep(1)
    tap(rid="menu")
    tap(text="Settings", exact=True)
    find(text="Local music")
    time.sleep(1)
    print("local music:", node_text("local_value"), "| downloads:", node_text("downloads_value"))
    shot(out, "18-settings.png")
    find(rid="clear_measures", scroll=True)
    time.sleep(1)
    before = f"{node_text('measures_count')} · {node_text('measures_space')}"
    print("saved measurements:", before)
    m = re.match(r"Statistics of (\d+) tracks? · (.+) on the phone", before)
    if not m or int(m[1]) < 5:
        raise SystemExit(f"the saved statistics are not counted: {before!r}")
    shot(out, "18-measures.png")

    # all of them in one CSV file, where the system picker says
    tap(rid="export_measures")
    find(text="Xena - statistics")  # the picker is open: its Save, not that of the settings
    tap(text="Save", exact=True)
    copy = os.path.join(out, "statistics.csv")
    def pulled():
        for path in sh("find /sdcard/ -name 'Xena - statistics*.csv' 2>/dev/null; true").strip().splitlines():
            subprocess.run(["adb", "pull", path, copy], capture_output=True, text=True)
        return os.path.exists(copy) and os.path.getsize(copy) > 0
    wait_for(pulled, "the CSV of all the statistics is saved")
    with open(copy, encoding="utf-8-sig", newline="") as f:
        lines = f.read().split("\r\n")
    print("all the statistics:", len(lines) - 2, "rows;", lines[0], "|", next((l for l in lines if "Glass Garden" in l), None))
    if not lines[0].startswith("source,folder,file,duration_s,") or len(lines) - 2 != int(m[1]) \
            or not any(l.startswith('"WebDAV · cloud.example.com","Elm Quartet - Masters","03 - Glass Garden.flac",219.0,') for l in lines):
        raise SystemExit("the CSV of all the statistics is not right")

    find(rid="clear_measures", scroll=True)
    tap(rid="clear_measures")
    tap(text="Clear", exact=True)
    find(text="Statistics of 0 tracks")
    after = f"{node_text('measures_count')} · {node_text('measures_space')}"
    print("after clearing:", after)
    size = re.search(r"· ([\d.]+) (B|kB|MB) on the phone", after or "")
    if not size or float(size[1]) * {"B": 1e-3, "kB": 1, "MB": 1000}[size[2]] > 40:
        raise SystemExit(f"the database does not shrink when cleared: {after!r}")
    shot(out, "18-measures-cleared.png")
    sh("input keyevent KEYCODE_BACK")


if __name__ == "__main__":
    main()
