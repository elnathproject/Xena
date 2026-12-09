#!/bin/bash
# Xena: Android music player for S3 and WebDAV.
# Copyright (C) 2026 Elnath Project. GPL-3.0-or-later: see the LICENSE file.
#
# Prepares the README screenshots (run by .github/workflows/screenshots.yml):
#  - a sample library of invented albums, made of quiet tones with generated cover art;
#  - a throwaway certificate authority and a certificate for cloud.example.com, a name that a local
#    dnsmasq resolves to 10.0.2.2 (the host seen from the emulator, started with -dns-server 127.0.0.2);
#  - a debug overlay, picked up by app/build.gradle.kts through XENA_SCREENSHOT_DIR, that makes the
#    debug APK trust that authority (Xena only accepts WebDAV over HTTPS);
#  - an rclone WebDAV server on https://127.0.0.1:8443/, left running in the background;
#  - for the personal certificate (0.8.0), two more on ports 8444 and 8445 with two self-signed
#    certificates that the debug APK does not trust and that have no name in the SAN field, as many
#    made at home; pi.example.com resolves to the host too.
# Needs ffmpeg, openssl, rclone and dnsmasq.  Usage: bash prepare.sh <work folder>
set -euo pipefail
W=${1:?work folder}
mkdir -p "$W/lib" "$W/cert" "$W/overlay/res/raw" "$W/overlay/res/xml"

# --- certificates, valid two days
cd "$W/cert"
openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.pem -days 2 -subj "/CN=Xena screenshots CA" \
  -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -keyout server.key -out server.csr -subj "/CN=cloud.example.com" 2>/dev/null
printf 'subjectAltName=DNS:cloud.example.com,IP:10.0.2.2,IP:127.0.0.1\nextendedKeyUsage=serverAuth\nbasicConstraints=CA:FALSE\n' > ext.cnf
openssl x509 -req -in server.csr -CA ca.pem -CAkey ca.key -CAcreateserial -out server.pem -days 2 -extfile ext.cnf 2>/dev/null

# --- debug overlay: trust the throwaway authority besides the system ones
cp ca.pem "$W/overlay/res/raw/screenshot_ca.pem"
cat > "$W/overlay/res/xml/screenshot_network.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors>
            <certificates src="system" />
            <certificates src="@raw/screenshot_ca" />
        </trust-anchors>
    </base-config>
</network-security-config>
XML
cat > "$W/overlay/AndroidManifest.xml" <<'XML'
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:networkSecurityConfig="@xml/screenshot_network" />
</manifest>
XML

# --- sample library: album folder | cover colours | format | track titles
cover() { # $1 file, $2 $3 colours, $4 seed
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=600x600:c0=$2:c1=$3:x0=0:y0=0:x1=600:y1=600:seed=$4" \
    -frames:v 1 -q:v 3 "$1"
}
tone() { # $1 output, $2 frequency, $3 seconds, $4 cover, $5 title, $6 album, $7 artist, $8 track number
  local f=$2 d=$3
  local audio="sine=f=$f:d=$d,volume=0.08[a0];sine=f=$((f * 3 / 2)):d=$d,volume=0.04[a1];[a0][a1]amix=inputs=2,afade=t=in:d=2,afade=t=out:st=$((d - 3)):d=3"
  local meta=(-metadata "title=$5" -metadata "album=$6" -metadata "artist=$7" -metadata "track=$8")
  case "$1" in
    *.mp3) ffmpeg -loglevel error -y -i "$4" -filter_complex "$audio[out]" \
             -map "[out]" -map 0 -t "$d" -c:a libmp3lame -b:a 32k -c:v copy -id3v2_version 3 \
             -metadata:s:v title="Album cover" -metadata:s:v comment="Cover (front)" "${meta[@]}" "$1" ;;
    *.flac) ffmpeg -loglevel error -y -i "$4" -filter_complex "$audio[out]" \
             -map "[out]" -map 0 -t "$d" -ar 22050 -ac 1 -c:a flac -c:v copy -disposition:v attached_pic "${meta[@]}" "$1" ;;
  esac
}
album() { # $1 folder, $2 artist, $3 album, $4 $5 colours, $6 seed, $7 extension, rest: titles
  local dir="$W/lib/$1" artist=$2 name=$3 c0=$4 c1=$5 seed=$6 ext=$7; shift 7
  mkdir -p "$dir"; cover "$W/cover_$seed.jpg" "$c0" "$c1" "$seed"
  local n=1 f=196
  for t in "$@"; do
    tone "$dir/$(printf %02d $n) - $t.$ext" $f $((140 + (n * 37) % 120)) "$W/cover_$seed.jpg" "$t" "$name" "$artist" $n
    n=$((n + 1)); f=$((f + 22))
  done
}
album "Elm Quartet - Night Studies" "Elm Quartet" "Night Studies" 0x1d2b53 0xd1a054 11 mp3 \
  "Lantern" "Slow Tide" "Glass Garden" "Northern Window" "Afterglow" "Coda"
album "Harbour Lights - Field Recordings" "Harbour Lights" "Field Recordings" 0x0f5c5c 0xe0e6d8 23 mp3 \
  "Pier at Dawn" "Ferry Horns" "Rain on Sails" "Night Market"
album "Live at the Old Mill (2025)" "Various Artists" "Live at the Old Mill" 0x5a1e2c 0xf2b880 37 flac \
  "Opening" "Wheel and Water" "Millstone" "Encore"
album "Solo Piano Sketches" "Mara Ollen" "Solo Piano Sketches" 0x2e2e2e 0x9fb8c8 41 mp3 \
  "Sketch in A" "Sketch in D" "Small Hours" "Winter Light" "Last Sketch"
find "$W/lib" -type f | sort

# --- WebDAV server over HTTPS, no authentication (the emulator reaches it as 10.0.2.2)
nohup rclone serve webdav "$W/lib" --addr 127.0.0.1:8443 --cert "$W/cert/server.pem" --key "$W/cert/server.key" --dir-cache-time 1s \
  > "$W/rclone.log" 2>&1 &
for _ in $(seq 20); do curl -sf --cacert "$W/cert/ca.pem" -X PROPFIND -H "Depth: 1" https://127.0.0.1:8443/ >/dev/null && break; sleep 1; done
curl -sf --cacert "$W/cert/ca.pem" -X PROPFIND -H "Depth: 1" https://127.0.0.1:8443/ | grep -io "<d:href>[^<]*" | head
# --- the same library behind two self-signed certificates, for the personal certificate
for n in 1 2; do
  openssl req -x509 -newkey rsa:2048 -nodes -keyout "$W/cert/pi$n.key" -out "$W/cert/pi$n.pem" -days 2 \
    -subj "/CN=raspberrypi" 2>/dev/null
  nohup rclone serve webdav "$W/lib" --addr 127.0.0.1:844$((3 + n)) --cert "$W/cert/pi$n.pem" --key "$W/cert/pi$n.key" \
    --dir-cache-time 1s > "$W/rclone-pi$n.log" 2>&1 &
done
openssl x509 -in "$W/cert/pi1.pem" -noout -fingerprint -sha256 | cut -d= -f2 > "$W/pi1.fingerprint"
for _ in $(seq 20); do curl -sfk -X PROPFIND -H "Depth: 1" https://127.0.0.1:8445/ >/dev/null && break; sleep 1; done
# --- DNS for the emulator: cloud.example.com is the test server, everything else goes on to 8.8.8.8
sudo dnsmasq --listen-address=127.0.0.2 --bind-interfaces --port=53 --no-resolv --server=8.8.8.8 \
  --address=/cloud.example.com/10.0.2.2 --address=/pi.example.com/10.0.2.2 --pid-file="$W/dnsmasq.pid"
echo "XENA_SCREENSHOT_DIR=$W/overlay" >> "${GITHUB_ENV:-/dev/null}"
