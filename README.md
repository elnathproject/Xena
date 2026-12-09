# Xena

An Android music player that streams a personal music collection straight from an S3-compatible bucket or a WebDAV server (Nextcloud, ownCloud, a NAS, `rclone serve webdav`…), with no server of its own in between. Browse the folders and play a whole folder from start to finish, also with the screen off. Tracks and folders of the server can be downloaded to listen without network, and Xena plays a music folder of the phone as well. Besides the usual formats it reads AIFF and WavPack.

**Headphone correction built in.** Pick your headphones or earphones from about 9000 models and Xena equalizes everything it plays according to the measured response of that model, towards AutoEq's reference target curve. Keep your own headphones as favorites and switch between them with one tap, even offline. The profiles come from [AutoEq](https://github.com/jaakkopasanen/AutoEq) ([autoeq.app](https://autoeq.app/)) by Jaakko Pasanen: an open project that has collected and processed measurements from many independent reviewers (oratory1990, crinacle, Rtings, Innerfidelity and others) and turned them into ready-to-use corrections for thousands of headphones. Xena only reads its published results; all the measuring and fitting work is AutoEq's and its contributors'. See [Headphone correction](#headphone-correction) below.

**Loudness statistics for people who make music.** Press and hold a track, then **Info** → **Calculate statistics**: Xena measures the whole file and gives its **true peak, RMS, LUFS-M, LUFS-S, LUFS-I and LRA**, according to the ITU-R BS.1770-4 and EBU R128 standards. You can check a mix or a master on the phone, right where it is stored (the bucket, the WebDAV server or the phone itself), and compare it with your references, without opening a DAW. Everything is computed on the phone and the file is measured as it is, untouched by the headphone correction. **Statistics of this folder** puts the tracks of an album side by side and exports the table as CSV. See [Track statistics](#track-statistics) below.

<p>
  <img src="docs/screenshots/6-statistics.png" width="260" alt="Info of a 24-bit FLAC track: format, tags, true peak, RMS, LUFS-M, LUFS-S, LUFS-I and LRA">
  <img src="docs/screenshots/7-folder-statistics.png" width="260" alt="Statistics of a folder: LUFS-I, true peak and LRA of each track">
</p>

License: GPL-3.0-or-later (see `LICENSE`). The interface is in English, with an Italian translation used when the phone is set to Italian (`app/src/main/res/values-it/`).

## Why

There was no free and open-source Android music player that talks to S3 directly. The alternatives tried before writing Xena all fell short: rclone-based apps play one track at a time and stop at the end of each track; serving the bucket over WebDAV to another player works but needs two apps and a server to start every time; popular players such as VLC or Musicolet do not read S3 or WebDAV at all. Xena reads both, so the same app works with an S3 bucket and with any WebDAV share.

## Screenshots

<p>
  <img src="docs/screenshots/1-library.png" width="200" alt="Library: the album folders at the top of a WebDAV source">
  <img src="docs/screenshots/2-playing.png" width="200" alt="An album open, with a track playing and its cover art in the player bar">
  <img src="docs/screenshots/5-expanded.png" width="200" alt="The player bar expanded: time, shuffle and repeat">
  <img src="docs/screenshots/3-settings.png" width="200" alt="Settings of a WebDAV source">
</p>
<p>
  <img src="docs/screenshots/4-notification.png" width="410" alt="Media controls in the notification shade">
</p>

The albums are invented: tones with generated cover art, served by a local WebDAV test server. The images are made by the manual workflow `screenshots.yml` on an Android emulator (`tools/screenshots/`).

## Features (version 0.11.0)

- **Two kinds of source,** chosen at the top of the settings; both stay saved and switching back and forth needs no retyping:
  - **S3:** endpoint, region, bucket, starting folder, access key and secret key. The bucket can be picked from a drop-down list fetched from the server (`ListBuckets`, run automatically after an import) or typed in by hand when the keys are not allowed to list buckets.
  - **WebDAV:** address of the WebDAV folder (HTTPS only), user name, password and starting folder. For Nextcloud the address is `https://<server>/remote.php/dav/files/<user>/`.
- **Personal certificate:** for a server of your own with a certificate you made yourself (for example a Raspberry Pi at home), a switch in the settings of S3 and of WebDAV, off by default, lets Xena trust that one certificate for that one server. Import it from a `.crt`, `.pem` or `.der` file, or press **Test the connection**: Xena shows the certificate the server presents (host, subject, issuer, dates, SHA-256 fingerprint) and keeps it only if you confirm, when you press **Save**. See [Using a self-signed certificate](#using-a-self-signed-certificate).
- **Import from `rclone.conf`:** sections with `type = s3` or `type = webdav` (the WebDAV password, which rclone stores obscured, is decoded). After an import the app offers to delete the file, which holds the credentials almost in clear text. A button tests the connection.
- **Two places for the music,** at the top of the screen: **Server** (the S3 bucket or WebDAV server) and **Phone** (a folder of the phone or of the SD card, for example Music, chosen with the system picker). On the first start Xena asks where the music is; then it remembers the last view and the last folder of each.
- **Formats:** mp3, flac, ogg (Vorbis, Opus), m4a and aac, wav, AIFF and AIFF-C (`.aif`, `.aiff`, `.aifc`: 8 to 32 bits, little-endian `sowt`, float) and WavPack (`.wv`, lossless and lossy; float files are played at 24 bits, multichannel files as their first two channels).
- **Folder browsing:** tap a folder to open it; go up with the «Parent folder» row at the top of the list, the back button or the breadcrumb chips. The app reopens the last folder you visited. Tapping the title in the player opens the folder of the track that is playing. Next to each track are its format and its duration. Names are sorted naturally (`2 - …` before `10 - …`), ignoring case and accents. Only the files of the formats above are listed; hidden files and macOS `._*` files are skipped.
- **Search:** the magnifier at the top filters the folder on screen while you type, ignoring case and accents; every word must appear, in any order. Tapping a track found plays the whole folder from it.
- **Play this folder:** all the tracks of the folder in order; tapping a track starts from it and carries on with the following ones.
- **Player bar** at the bottom of the screen with the cover art embedded in the track (when there is one), previous, play/pause, next and a progress bar that can be dragged to move within the track. A long title scrolls while the track plays, as in the media widget. Tapping the handle at the top of the bar (or the cover art) shows more controls: elapsed and total time, **shuffle** and **repeat** (all the tracks, or this track only); they stay set at the next start.
- **Queue:** the queue button in the expanded player lists the tracks in the order they will play. Tap one to play it, drag it by ≡ to move it, swipe it sideways to remove it. Press and hold a track in a folder → **Play next** or **Add to queue**. With shuffle on the list follows the shuffled order, and tracks can be removed but not moved.
- **Track info:** press and hold a track → **Info** shows the file name, format (with the average bitrate of the audio, and «VBR» for mp3 files that declare it), duration, sample rate, bit depth and tags. **Calculate statistics** measures the whole track: true peak, RMS, highest momentary and short-term loudness (LUFS-M, LUFS-S), integrated loudness (LUFS-I) and loudness range (LRA). See [Track statistics](#track-statistics).
- **Statistics of a folder:** ⋮ menu → **Statistics of this folder** (or press and hold a folder) lists its tracks with LUFS-I, true peak and LRA. **Calculate** measures the missing ones; **Export CSV** saves all the values.
- **Analyzer:** the bars button in the expanded player opens, on the whole screen, the live measurements of what is playing: spectrum, phase correlation, goniometer, stereo scope and peak meter. See [Analyzer](#analyzer).
- **Gapless:** the next track is loaded while the current one plays, and the encoder delay and padding that MP3, AAC, Vorbis and Opus files declare are trimmed, so live albums and continuous mixes play without a gap, also from the server.
- **Last track:** when Xena opens it shows the track that was playing, paused at the same point, with the same queue; play carries on from there.
- **Folders:** ⋮ menu → **Phone folder** and **Downloads folder** show the folder in use and change it. They are independent: changing one does not move the other. Tracks already downloaded stay where they are.
- **Downloads:** press and hold a track or a folder of the server → **Download** (a folder includes its subfolders; the ⋮ menu also has **Download this folder**). The files go into `Xena/<bucket or server>/…` inside the downloads folder, with the same folders as on the server: normal music files that other apps can play too, and that stay if Xena is uninstalled. At the first download Xena says where they will go (the folder of the Phone view, if there is one) and asks to confirm it or to choose another folder. The progress is in a notification, which can cancel it, and the download goes on with Xena closed. Downloaded tracks are marked ✓ and always play from the phone, without network, also in the Server view. Press and hold again (in Server, or in Phone inside `Xena`) to remove a download.
- **Background playback** with controls in the notification and on the lock screen; playback pauses when headphones are unplugged. Removing Xena from the recent apps stops playback and closes it; when paused, swiping away the notification (or the media control in the quick settings) closes it too.
- **About** in the ⋮ menu: version, credits (AutoEq, the WavPack decoder, the libraries) and license.
- **Headphone correction** from AutoEq: see [Headphone correction](#headphone-correction).

## Headphone correction

Every pair of headphones colours the sound in its own way: more bass, a peak in the treble, a dip in the presence range. [AutoEq](https://github.com/jaakkopasanen/AutoEq) compares the frequency response measured for each model with a target curve and computes the equalizer that brings it closer to that target. Xena applies that equalizer while it plays.

- **Choosing:** ⋮ menu → **Headphone correction**. Type part of the model name (or of the source, such as `oratory1990`) and tap the result. Next to each model is who measured it and on which rig: the same headphones often appear several times, measured by different reviewers.
- **Favorites:** a long press adds a model to the favorites (★, at the top of the list) or removes it. With two or three headphones of your own, switching between them takes one tap.
- **Quick switch:** the headphones next to **Server** and **Phone** are amber while the correction is on. A tap turns it off; another tap turns the same profile back on, without the network. A long press opens the list of the models.
- **Always on:** the correction in use stays on at every start of the app, until you pick another one or press **Turn off**.
- **Offline:** the chosen profile and the favorites are saved on the phone, whole, so they work without the network.
- **Up to date:** at every start Xena checks whether AutoEq has published new profiles (one request; nothing is downloaded when the list has not changed) and says how many are new.
- **What it does to the sound:** a preamp (negative, to leave headroom) and up to ten peaking and shelf filters, exactly as AutoEq publishes them in its `ParametricEQ.txt` files.

AutoEq covers headphones and earphones only, not loudspeakers.

**Credits.** All the profiles are the work of [AutoEq](https://github.com/jaakkopasanen/AutoEq) by Jaakko Pasanen and its contributors (MIT license), built on measurements published by independent reviewers. If the correction is useful to you, the AutoEq project deserves the credit and a star; [autoeq.app](https://autoeq.app/) offers the same profiles for many other equalizers and devices.

## Track statistics

Useful to whoever mixes or masters music: LUFS-I is the value streaming services use to level the volume of the tracks, true peak tells whether the conversion to a lossy format or to analogue can distort, LRA and the two maximum loudness values describe the dynamics.

| Value | What it is |
|---|---|
| True peak (dBTP) | The highest level of the signal, including the peaks between one sample and the next. |
| RMS (dBFS) | The average level of all the samples, channels together. A full-scale sine measures −3.0. |
| LUFS-M | The highest momentary loudness (windows of 400 ms). |
| LUFS-S | The highest short-term loudness (windows of 3 s). |
| LUFS-I | The integrated loudness of the whole track, with the gates of the standard. |
| LRA (LU) | The loudness range: how far apart the quiet and the loud parts are. |
| Streaming | How far LUFS-I is from −14 LUFS, the level Spotify, YouTube, Tidal and Amazon Music bring the tracks to: a louder track is turned down by that much. Apple Music uses −16 LUFS, so there the track is turned down 2 dB more. |

**A whole folder.** The statistics of a folder show the tracks in a table, with the range of their LUFS-I and the highest true peak: a quick check that the tracks of an album belong together. Only the tracks directly in the folder are listed, not those of its subfolders. The calculation goes on while the table is open, one track at a time, and can be stopped and resumed. A tap on a track opens its info. The CSV file has all the values (duration, true peak, RMS, LUFS-M, LUFS-S, LUFS-I, LRA, distance from −14 LUFS), with commas and decimal points.

**Saved results.** Every result stays on the phone, so a track is read only once. If the size or the date of the file changes, for example after exporting a new version of a mix under the same name, Xena measures it again.

The measurements follow ITU-R BS.1770-4, EBU Tech 3341 and EBU Tech 3342, and describe the file as it is: the headphone correction does not change them. Playback goes on while they are computed. For a track of the server that has not been downloaded, Xena has to read the whole file from the network. Closing the popup stops the calculation. Lossy files (mp3, AAC, Vorbis, Opus) have no bit depth and are measured after decoding.

## Analyzer

Five live graphs of what is playing, one per page: swipe sideways to go from one to the next. They work upright and sideways (the turning arrow rotates the screen also when the automatic rotation is off), stop with the music and follow what you hear. They always measure **the original sound of the track, before the headphone correction**, at its full bit depth.

- **Spectrum:** peak and RMS curves, together or one at a time; 0 dB is a full-scale sine. Hold a finger on the graph to stop it and read frequency, note and level. The choices under the graph:
  - **Speed:** Fast, Normal, Gentle, Slow, or Infinite, which keeps the highest peaks and the average of the track until it ends or you press **Reset**.
  - **Smoothing:** raw, 1, 1/3, 1/6 or 1/12 of an octave, or **Human**, the resolution of the ear (ERB).
  - **Slope:** 0, 3 or 4.5 dB per octave around 1 kHz (with 3, pink noise is flat; with 4.5 so is most finished music, roughly), or the K weighting of the LUFS.
  - **Channel:** left and right together, left, right, mid or side.
- **Phase correlation:** how alike the two channels are at each frequency, and as a whole in the bar below. +1 is mono, 0 nothing in common, below 0 (red) the sound is lost in part when it is played in mono.
- **Goniometer:** each pair of samples is a point. A vertical line is mono, a horizontal one opposite phase, a round cloud a wide stereo image. The size follows the level.
- **Stereo scope:** how loud the sound is in each direction, from left to right. The red corners are sounds in opposite phase.
- **Peak meter:** true peak of each channel (amber, with the highest of the last 1.5 seconds as a line) and RMS (violet). The line above gives the highest true peak of the track, until **Reset**.

<p align="center">
  <img src="docs/screenshots/8-spectrum.png" width="160" alt="Spectrum: peak and RMS curves">
  <img src="docs/screenshots/9-correlation.png" width="160" alt="Phase correlation at each frequency">
  <img src="docs/screenshots/10-goniometer.png" width="160" alt="Goniometer">
  <img src="docs/screenshots/11-stereo-scope.png" width="160" alt="Stereo scope">
  <img src="docs/screenshots/12-peak-meter.png" width="160" alt="Peak meter of the two channels">
</p>

The choices of the spectrum are inspired by those of analyzers such as TDR Prism, but the code and the exact speeds are Xena's own. The size and the window of the FFT follow [Open Spectrum Analyzer](https://github.com/hamelatoire-plugins/open-spectrum-analyzer) (GPL-3.0-or-later).

## How it works

- **Sources:** all of them sit behind one small interface (`source/Source.kt`): list a folder, give the address of a track. Keys are always relative to the root of the source, so browsing, sorting and playback do not depend on the protocol. Each queued track carries where it comes from (`r:`, `d:` or `p:` before the key, `data/Paths.kt`), and the playback service builds its address only when it opens it.
- **Phone and downloads folders:** the Storage Access Framework (`source/Local.kt`): Xena gets access to the chosen folders only (read, and write for the downloads), kept across restarts, and asks for no permission over the other files of the phone. The access to a folder is given back to Android only when neither setting uses it any more.
- **Downloads:** a foreground service (`download/DownloadService.kt`) downloads one file at a time into `Xena/…` of the downloads folder, writing `….part` and renaming it only when complete. A server track with a local copy plays from the local file. Names are written as Android's storage accepts them (`: ? * " < > | \` become `_`, `.` and `..` segments too), so a listing can never write outside the downloads folder and the ✓ marks still match.
- **AIFF and WavPack:** ExoPlayer reads neither, so Xena adds two extractors (`formats/`). AIFF and AIFF-C are uncompressed: the samples are turned into little-endian PCM, and seeking is exact. WavPack is decoded by the Java WavPack decoder of Peter McQuillan (`com/beatofthedrum/wvdecoder`, BSD license); a seek jumps to the proportional byte position and the decoder restarts at the next block, whose first sample gives the exact time. The headphone correction applies to these formats too.
- **Durations in the list:** a listing has no durations, so Xena reads each from the beginning of its file the first time its row appears (`ui/Durations.kt`), skipping the cover art of mp3 and FLAC files, and keeps it on the phone until size or date of the file change.
- **Track info:** `info/TrackReader.kt` opens the track with the same addresses, trust rule and extractors as playback (`playback/TrackSource.kt`), but outside the player. Format and tags need only the beginning of the file; the tags that ExoPlayer does not read (the ID3 and `LIST INFO` chunks of WAV, the ID3 chunk of AIFF, the APEv2 tag of WavPack) are looked for where they are, without reading the rest. For the statistics the decoder of the phone runs as fast as it can, with float output where it supports it, and the encoder delay and padding are trimmed. The meter (`info/Loudness.kt`) has the test signals of EBU Tech 3341 and 3342 among the unit tests, and the emulator test compares its results with those of ffmpeg (`ebur128`, `astats`) on files of eight formats.
- **Analyzer:** a thin layer around the audio output of the player (`playback/SoundTap.kt`) copies the decoded samples with their times into a ring buffer, only while the analyzer is open, so no microphone permission is needed. The player runs ahead of what is heard: each graph reads the samples of the moment being heard. The spectrum is an FFT of about 170 ms with a Hann window, up to 60 times a second (`spectrum/Spectrum.kt`); correlation, directions and levels read every sample once (`spectrum/StereoMeter.kt`). The unit tests check levels, channels, speeds and smoothing with known signals, and the emulator test reads a tone of known level with the headphone correction on.
- **Last track:** the playback service saves the queue, the track and the position at every change of track, pause or seek, and every 15 seconds while playing; at the next start it restores them paused, without loading anything until play is pressed.
- **Gapless:** ExoPlayer loads the next track as soon as the current one is loaded to the end; the buffer is larger than its default (up to two minutes or 32 MB), so the next track is on the phone in time also over an unsteady connection. The headphone correction keeps its filter memory from one track to the next, so a continuous recording has no click at the cut. A test on the emulator (`tools/screenshots`) plays a tone cut into three files in each format (WAV, FLAC, MP3, Vorbis, Opus, AAC, AIFF, WavPack) and checks, with a probe of digital silence in debug builds, that there is no silence or underrun between files of the same format. A short pause remains only where the sample rate changes (for example from an Opus file at 48 kHz to a FLAC file at 44.1 kHz), because Android's audio output has to be opened again.
- **S3 listing:** `ListObjectsV2` with `delimiter=/`, following the pagination past 1000 items.
- **S3 tracks:** presigned URLs (SigV4, `UNSIGNED-PAYLOAD`) created when each track is opened, by a Media3 `ResolvingDataSource`. A signature is valid for one hour, so it is always fresh, even during long listening sessions and on every seek.
- **WebDAV listing:** `PROPFIND` with `Depth: 1` (`webdav/WebDav.kt`), sent with OkHttp because Android's `HttpURLConnection` does not allow that method. Only the last segment of each `href` is used, so full URLs, absolute paths and relative paths all work; tested with responses in the style of Nextcloud, Apache and rclone.
- **WebDAV tracks:** plain HTTPS reads with range requests and Basic authentication. The password travels only in the `Authorization` header added when the track is opened, never in the track URI. Plain `http://` is refused, so the password is never sent in clear text.
- **SigV4 signing:** a small implementation of its own (`s3/SigV4.kt`) instead of the full AWS SDK, checked in the unit tests against the official AWS test vectors.
- **Addressing:** path style (`https://endpoint/bucket/key`) by default, virtual-host style as an option. Keys are encoded segment by segment in UTF-8, so names with spaces, accents and apostrophes work.
- **Personal certificate:** one rule (`net/PinnedTrust.kt`) for the three ways Xena reaches the server: OkHttp for the WebDAV listing and for playback, `HttpsURLConnection` for the S3 requests and the downloads. The system verification comes first; only when it fails, with the switch on and only for the host of the source, the connection is accepted if the certificate presented by the server is the saved one, byte for byte (SHA-256 of the whole certificate), and the saved certificate is still valid. The host name check follows the same rule: the standard check, then the saved certificate for the host of the source only. A different certificate is refused, with its new fingerprint; nothing is updated without a new **Test the connection** and a confirmation. The rule is set on each connection, never as the default of the app: AutoEq and any other host keep the system trust only, and a redirect to another host does not carry the personal certificate. With the switch off nothing changes. Since 0.8.0 playback goes through OkHttp: when a server redirects a track to another host, OkHttp does not forward the WebDAV password there.
- **Credentials:** the S3 keys and the WebDAV password are encrypted with AES-GCM and a key kept in the Android Keystore (`data/ConfigStore.kt`). They never appear in logs, error messages or `toString()`. Android backup is disabled.
- **Headphone correction:** the list of models is AutoEq's `results/INDEX.md`, saved on the phone and checked at every start with a conditional request (`If-None-Match`): when it has not changed GitHub answers 304 and nothing is downloaded. The chosen profile (`… ParametricEQ.txt`) is saved whole, so the correction works offline. The filters are the biquads of the «Audio EQ Cookbook» (peaking and shelves with Q, as in AutoEq), applied per channel by a Media3 audio processor (`eq/EqProcessor.kt`) on the 16-bit PCM between the decoder and the output, recomputed for the sample rate of each track; the unit tests check their response.
- **Network and privacy:** the app contacts the configured server (to browse, play and download) and, for the headphone correction, `raw.githubusercontent.com` (the AutoEq list at every start, a profile when one is chosen), always over HTTPS; plain `http://` stays refused, also with a personal certificate. The connections to `raw.githubusercontent.com` always use the system trust only. No analytics, ads or other third-party services.
- **Dependencies:** AndroidX Media3 (ExoPlayer, MediaSession, OkHttp data source), AndroidX Core, Activity and RecyclerView, OkHttp, all Apache-2.0. The Java WavPack decoder by Peter McQuillan (BSD license), included in the source. Shuffle, repeat, queue, search, headphone, equalizer and rotation icons from Material Design icons (Apache-2.0). Headphone profiles from AutoEq by Jaakko Pasanen (MIT), downloaded at run time and not included in the app; the measurements come from the sources named next to each model.

Requires Android 8.0 (API 26) or later.

## Using a self-signed certificate

A server at home (a Raspberry Pi with `rclone serve webdav`, MinIO, Nextcloud…) often has no certificate from a public authority. Make one with the name or the address the phone uses in the SAN field, valid for example two years:

```
openssl req -x509 -newkey rsa:2048 -nodes -days 730 \
  -keyout server.key -out server.crt -subj "/CN=raspberrypi.local" \
  -addext "subjectAltName=DNS:raspberrypi.local,IP:192.168.1.10"
```

Give `server.crt` and `server.key` to the server (for example `rclone serve webdav --cert server.crt --key server.key …`). In Xena, turn on **Trust a personal certificate for this server**, then either import `server.crt` (copied to the phone; it holds no secret, unlike `server.key`) or press **Test the connection** and compare the fingerprint shown with the one of the file (`openssl x509 -in server.crt -noout -fingerprint -sha256`). Then press **Save**.

Xena fixes that single certificate for that single server instead of trusting a certificate authority installed in Android: an authority installed in the phone could vouch for any site, and since Android 7 apps ignore user-installed authorities anyway unless they are built to accept them. A fixed certificate gives nobody else that power. When the certificate expires or is replaced on the server, Xena refuses the new one until you check it with **Test the connection** and confirm it.

## Building

GitHub Actions (`.github/workflows/build.yml`) runs on every push to `main`: it runs the unit tests, then builds a release APK signed with the project's fixed key and attaches it to the run (artifact «Xena»). Pushing a `v*` tag also publishes a release with the APK.

The signing key is stored in the repository secrets `XENA_KEYSTORE_BASE64` (a base64-encoded PKCS#12 file with the alias `xena`) and `XENA_KEYSTORE_PASSWORD`. Forks need their own key: without these secrets the workflow stops before building. Keep a backup of the key: if it is lost, new versions can no longer be installed over the old ones (the app has to be uninstalled and set up again).

To build locally, run `./gradlew assembleDebug` (JDK 17 and the Android SDK are needed).

## Installing

Download `Xena.apk` from the latest release and open it on the phone; Android asks to allow installing apps from that source. New versions signed with the same key install over the previous one and keep the settings.
