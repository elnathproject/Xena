# Xena user guide

[← Back to the README](../README.md)

- [Connecting to your music](#connecting-to-your-music)
- [Browsing and playing](#browsing-and-playing)
- [Downloads](#downloads)
- [Track info and statistics](#track-info-and-statistics)
- [Analyzer](#analyzer)
- [Headphone correction](#headphone-correction)

## Connecting to your music

On the first start Xena asks where the music is. At the top of the screen there are always two places: **Server** (an S3 bucket or a WebDAV server) and **Phone** (a folder of the phone or of the SD card, chosen with the system picker). Xena remembers the last view, and the last folder of each. The server is set in ⋮ → **Server connection**; the folder of the phone, the downloads folder and the saved measurements are in ⋮ → **Settings**.

<p>
  <img src="screenshots/3-settings.png" width="220" alt="Server connection of a WebDAV source">
  <img src="screenshots/1-library.png" width="220" alt="The album folders at the top of a WebDAV source">
</p>

### S3

Endpoint, region, bucket, starting folder, access key and secret key. The bucket can be picked from a list fetched from the server, or typed in by hand when the keys are not allowed to list the buckets. Xena only reads, so a key with read and list permission is enough.

### WebDAV

Address of the folder (HTTPS only), user name, password and starting folder. For Nextcloud the address is `https://<server>/remote.php/dav/files/<user>/`.

The settings of S3 and of WebDAV both stay saved: switching from one to the other needs no retyping.

### Import from rclone.conf

Xena reads the sections with `type = s3` or `type = webdav`, and decodes the WebDAV password that rclone stores obscured. After an import it offers to delete the file, which holds the credentials almost in clear text.

### A server at home, with its own certificate

A Raspberry Pi with `rclone serve webdav`, MinIO or Nextcloud often has no certificate from a public authority. You can make one, with the name or the address the phone uses in the SAN field, valid for example two years:

```
openssl req -x509 -newkey rsa:2048 -nodes -days 730 \
  -keyout server.key -out server.crt -subj "/CN=raspberrypi.local" \
  -addext "subjectAltName=DNS:raspberrypi.local,IP:192.168.1.10"
```

1. Give `server.crt` and `server.key` to the server, for example `rclone serve webdav --cert server.crt --key server.key …`.
2. In ⋮ → **Server connection** turn on **Trust a personal certificate for this server**.
3. Import `server.crt` (a `.crt`, `.pem` or `.der` file; it holds no secret, unlike `server.key`), or press **Test the connection** and compare the fingerprint shown with the one of the file: `openssl x509 -in server.crt -noout -fingerprint -sha256`.
4. Press **Save**.

Xena trusts that single certificate for that single server. A certificate authority installed in Android could instead vouch for any site, and since Android 7 apps ignore those authorities anyway unless they are built to accept them. When the certificate expires or is replaced on the server, Xena refuses the new one until you check it with **Test the connection** and confirm it.

## Browsing and playing

- **Formats:** mp3, FLAC, Ogg (Vorbis, Opus), m4a and AAC, WAV, AIFF and AIFF-C (`.aif`, `.aiff`, `.aifc`: 8 to 32 bits, little-endian `sowt`, float) and WavPack (`.wv`, lossless and lossy, up to 32 bits and 32-bit float, multichannel files as their first two channels). Other files, hidden files and macOS `._*` files are not listed.
- **Folders:** tap a folder to open it; go up with «Parent folder», the back button or the names at the top. Names are sorted naturally (`2 - …` before `10 - …`). Next to each track are its format and its duration.
- **Search:** the magnifier searches the folder on screen and all its subfolders while you type, so from the top of the server it searches the whole library. Every word must appear, in any order; case and accents do not matter. Folders are found by their name and tracks by their title, with the folder they are in written below. Tap a track found in a subfolder to open its album and play it from there. The first search in a folder reads its subfolders: on S3 it takes a moment, on WebDAV and in the phone folder one folder after the other, and the results grow while it reads. What it read is kept for ten minutes while Xena is open.
- **Playing:** the round button plays the whole folder in order; a tap on a track starts from it and carries on with the following ones.
- **Player bar:** previous, play/pause, next and a bar to move within the track. A tap on the title opens the folder of the track playing.
- **More controls:** a tap on the handle of the bar, or on the cover art, shows the time, **shuffle**, the **queue**, **repeat** (all the tracks, or this one only) and the **analyzer**.
- **Queue:** tap a track to play it, drag it by ≡ to move it, swipe it sideways to remove it. Press and hold a track in a folder → **Play next** or **Add to queue**. With shuffle on, the list follows the shuffled order: tracks can be removed but not moved.
- **Gapless:** live albums and continuous mixes play without a gap, also from the server. A short pause remains only where the sample rate changes.
- **In the background:** controls in the notification and on the lock screen. Playback pauses when the headphones are unplugged. Removing Xena from the recent apps closes it; when paused, so does swiping away the notification.
- **Starting again:** Xena opens on the track that was playing, paused at the same point, with the same queue.

<p>
  <img src="screenshots/5-expanded.png" width="220" alt="The player bar expanded: time, shuffle, queue, repeat and analyzer">
  <img src="screenshots/4-notification.png" width="410" alt="Media controls in the notification shade">
</p>

## Downloads

Press and hold a track or a folder of the server → **Download** (a folder includes its subfolders), or ⋮ → **Download this folder**.

- The files go into `Xena/<bucket or server>/…` inside the downloads folder, with the same folders as on the server. They are normal music files: other apps can play them, and they stay if Xena is uninstalled.
- At the first download Xena says where they will go and asks to confirm it or to choose another folder.
- The progress is in a notification, which can cancel it. The download goes on with Xena closed.
- Downloaded tracks are marked ✓ and always play from the phone, also in the Server view. Press and hold again to remove a download.
- ⋮ → **Settings** shows the folder of the Phone view (**Local music**) and the **Downloads folder**, and changes them. They are independent, and tracks already downloaded stay where they are.

## Track info and statistics

Press and hold a track → **Info** shows the file name, format, average bitrate of the audio (and «VBR» for the mp3 files that declare it), duration, sample rate, bit depth and tags. Lossy files have no bit depth.

**Calculate statistics** measures the whole track:

| Value | What it is |
|---|---|
| True peak (dBTP) | The highest level of the signal, including the peaks between one sample and the next. |
| RMS (dBFS) | The average level of all the samples, channels together. A full-scale sine measures −3.0. |
| LUFS-M | The highest momentary loudness (windows of 400 ms). |
| LUFS-S | The highest short-term loudness (windows of 3 s). |
| LUFS-I | The integrated loudness of the whole track, with the gates of the standard. |
| LRA (LU) | The loudness range: how far apart the quiet and the loud parts are. |
| Streaming | How far LUFS-I is from −14 LUFS, the level Spotify, YouTube, Tidal and Amazon Music bring the tracks to: a louder track is turned down by that much. Apple Music uses −16 LUFS, so there the track is turned down 2 dB more. |

**Loudness along the track.** Below the values, a graph of the LUFS-S from the beginning to the end, with the LUFS-I as a dashed line and the highest true peak in red. Put a finger on it to read time and level, and lift it to play the track from there. Tracks shorter than 3 seconds have no graph. The results saved by a version before 0.12.0 do not include it: press **Calculate again**.

**A whole folder.** ⋮ → **Statistics of this folder**, or press and hold a folder → **Statistics of the folder**. The tracks are in a table, with the range of their LUFS-I and the highest true peak. **Calculate** measures the missing ones. Only the tracks directly in the folder are listed, not those of its subfolders. The calculation goes on while the table is open, one track at a time, and can be stopped and resumed. A tap on a track opens its info. The CSV file has all the values (duration, true peak, RMS, LUFS-M, LUFS-S, LUFS-I, LRA, distance from −14 LUFS), with commas and decimal points. In LibreOffice Calc or Excel set to Italian or another language with the decimal comma, choose the comma as the separator and English (USA) as the language of the columns when importing, so that the values are read as numbers.

**Saved results.** Every result stays on the phone, so a track is read only once. If the size or the date of the file changes, for example after exporting a new version of a mix under the same name, Xena measures it again. In ⋮ → **Settings**, **Saved measurements** says how many tracks have statistics and how much space they take (about 1 MB for a thousand tracks); **Export statistics** writes all of them in one CSV file, from the servers and the phone, with the source (for example `WebDAV · cloud.example.com` or `Phone · Music`), the folder and the file name before the same columns as the table of a folder. **Clear statistics** forgets them, together with the durations already read, and leaves servers and settings as they are.

The measurements follow ITU-R BS.1770-4, EBU Tech 3341 and EBU Tech 3342, and describe the file as it is, without the headphone correction. Lossy files are measured after decoding. Playback goes on while they are computed. For a track of the server that has not been downloaded, Xena has to read the whole file from the network. Closing the popup stops the calculation.

## Analyzer

Six live graphs of what is playing, opened with the bars button in the expanded player. Swipe sideways to go from one to the next. They work upright and sideways (the turning arrow rotates the screen also when the automatic rotation is off), stop with the music and follow what you hear. They always measure **the original sound of the track, before the headphone correction**, at its full bit depth.

- **Spectrum:** peak and RMS curves, together or one at a time; 0 dB is a full-scale sine. Hold a finger on the graph to stop it and read frequency, note and level. The choices under the graph:
  - **Speed:** Fast, Normal, Gentle, Slow, or Infinite, which keeps the highest peaks and the average of the track until it ends or you press **Reset**.
  - **Smoothing:** raw, 1, 1/3, 1/6 or 1/12 of an octave, or **Human**, the resolution of the ear (ERB).
  - **Slope:** 0, 3 or 4.5 dB per octave around 1 kHz (with 3, pink noise is flat; with 4.5 so is most finished music, roughly), or the K weighting of the LUFS.
  - **Channel:** left and right together, left, right, mid or side.
- **Phase correlation:** how alike the two channels are at each frequency, and as a whole in the bar below. +1 is mono, 0 nothing in common, below 0 (red) the sound is lost in part when it is played in mono.
- **Goniometer:** each pair of samples is a point. A vertical line is mono, a horizontal one opposite phase, a round cloud a wide stereo image. The size follows the level.
- **Stereo scope:** how loud the sound is in each direction, from left to right. The red corners are sounds in opposite phase.
- **Peak meter:** true peak of each channel (amber, with the highest of the last 1.5 seconds as a line) and RMS (violet). The line above gives the highest true peak of the track, until **Reset**.
- **Loudness:** LUFS-M (400 ms), LUFS-S (3 s) and LUFS-I, with the highest values reached, the LRA and a dashed line at −14 LUFS. LUFS-I and LRA start when you open the analyzer, at each new track and with **Reset**, so they describe the part you have heard: the line above says how long it is. For the whole track use **Calculate statistics**.

The choices of the spectrum are inspired by those of analyzers such as TDR Prism, but the code and the exact speeds are Xena's own. The size and the window of the FFT follow [Open Spectrum Analyzer](https://github.com/hamelatoire-plugins/open-spectrum-analyzer) (GPL-3.0-or-later).

## Headphone correction

Every pair of headphones colours the sound in its own way: more bass, a peak in the treble, a dip in the presence range. [AutoEq](https://github.com/jaakkopasanen/AutoEq) compares the frequency response measured for each model with a target curve and computes the equalizer that brings it closer to that target. Xena applies that equalizer while it plays.

- **Choosing:** ⋮ menu → **Headphone correction**. Type part of the model name (or of the source, such as `oratory1990`) and tap the result. Next to each model is who measured it and on which rig: the same headphones often appear several times, measured by different reviewers.
- **Favorites:** a long press adds a model to the favorites (★, at the top of the list) or removes it. With two or three headphones of your own, switching between them takes one tap.
- **Quick switch:** the headphones next to **Server** and **Phone** are amber while the correction is on. A tap turns it off; another tap turns the same profile back on, without the network. A long press opens the list of the models.
- **Always on:** the correction in use stays on at every start of the app, until you pick another one or press **Turn off**.
- **Offline:** the chosen profile and the favorites are saved on the phone, whole, so they work without the network.
- **Up to date:** at every start Xena checks whether AutoEq has published new profiles (one request; nothing is downloaded when the list has not changed) and says how many are new.
- **What it does to the sound:** a preamp (negative, to leave headroom) and up to ten peaking and shelf filters, exactly as AutoEq publishes them in its `ParametricEQ.txt` files.
- **Quality:** the lossless files (FLAC, ALAC, WAV, AIFF, WavPack) are decoded, corrected and sent to the output in floating point, at their full bit depth, with or without the correction. The lossy formats are decoded in 16 bits, which is well below the noise of these codecs. Ogg Vorbis and Opus, whose decoder takes away the silence the encoder adds at the two ends, are then corrected in floating point too; MP3 and AAC, whose silence the player takes away, are corrected in 16 bits with a dither. When two tracks in a row take different paths (an MP3 followed by a FLAC file, for example), a pause of a few milliseconds can be heard between them, as when the sample rate changes.

AutoEq covers headphones and earphones only, not loudspeakers.
