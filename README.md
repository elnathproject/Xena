# Xena

**The Android audio player for people who make music.**

Your mixes, masters and references are already in a folder somewhere: a bucket, a NAS, a Nextcloud. Xena plays that folder on your phone, gives you the full loudness statistics of every track, and lets you monitor the sound as you listen, with a live spectrum, stereo and peak meters and the correction of your headphones. No DAW, no computer, no copies to send around.

- **[Your folder, from anywhere](#your-folder-from-anywhere).** Straight from S3 or WebDAV, or from the phone.
- **[Full statistics](#full-statistics).** LUFS, true peak, RMS and loudness range of a track or of a whole album.
- **[Monitoring](#monitoring).** Spectrum, phase correlation, goniometer, stereo scope, peak meter and LUFS, live, and the correction of your headphones.

<p align="center">
  <img src="docs/screenshots/2-playing.png" width="240" alt="An album in a WebDAV folder, with a track playing">
  <img src="docs/screenshots/6-statistics.png" width="240" alt="A 24-bit FLAC track: format, tags, true peak, RMS, LUFS, LRA and level on streaming">
  <img src="docs/screenshots/8-spectrum.png" width="240" alt="Live spectrum of the track playing, with peak and RMS curves">
</p>

**[Download the APK](https://github.com/elnathproject/Xena/releases/latest)** (Android 8.0 or later). Free and open source, no ads, no account, no tracking. In English and Italian.

## Your folder, from anywhere

Export a mix from the studio into your folder, then listen to it in the car, on the sofa or on the headphones you know best.

- **S3 and WebDAV, directly.** Any S3-compatible bucket, or Nextcloud, ownCloud, a NAS, `rclone serve webdav`. There is no server of ours in between and no sync to wait for.
- **A server at home too.** Xena can trust the self-signed certificate of your own Raspberry Pi, and only that one.
- **The files you work with.** WAV, AIFF, FLAC and WavPack, besides mp3, AAC, Ogg Vorbis and Opus. 24-bit, 32-bit and float files reach the output at their full resolution. Sample rate and bit depth are one press away.
- **Offline when you need it.** Download a track or a folder, or play a folder of the phone.
- **Gapless**, so an album or a continuous mix runs as you sequenced it.

## Full statistics

Press and hold a track → **Info** → **Calculate statistics**. Xena reads the whole file and gives:

| Value | What it tells you |
|---|---|
| **LUFS-I** | The loudness of the whole track, the value streaming services use to level the volume |
| **LUFS-M, LUFS-S** | The loudest moment, over 400 ms and over 3 s |
| **True peak** | The real peak, also between one sample and the next |
| **RMS** | The average level |
| **LRA** | How far apart the quiet and the loud parts are |
| **Loudness along the track** | A graph of the LUFS-S: how much the chorus rises, where the highest peak is. Tap it to listen from there |
| **Streaming** | How much the track would be turned down at −14 LUFS, or how far below it is |

<img src="docs/screenshots/7-folder-statistics.png" width="240" align="right" alt="Statistics of a folder: LUFS-I, true peak and LRA of each track">

**A whole album at once.** The statistics of a folder put its tracks side by side, so you see at a glance whether they belong together. **Export CSV** saves all the values.

**Export the mix again and Xena notices.** Results are kept on the phone; when the date or the size of a file changes, its old values are no longer used. In the settings you see how many tracks are measured and how much space they take, you can export all of them, from the servers and the phone, in one CSV file for your spreadsheet, and clear them.

**Numbers you can trust.** The measurements follow ITU-R BS.1770-4 and EBU R128 (Tech 3341 and 3342). They are checked with test signals built as those documents describe, and against ffmpeg on files of eight formats, with differences of no more than 0.1.

The file is measured as it is, on the phone, untouched by the headphone correction.

<br clear="right">

## Monitoring

### See what you hear

The bars button in the player opens the analyzer on the whole screen, upright or sideways. Swipe from one page to the next:

- **Spectrum** with peak and RMS curves, five speeds (one never falls, for the whole track), smoothing from raw to one octave or like the ear, slope or K weighting, and left, right, mid or side. Hold a finger on it to read frequency, note and level.
- **Phase correlation** at each frequency: see which part of the mix suffers in mono.
- **Goniometer** for the shape of the stereo image.
- **Stereo scope** for how loud the sound is in each direction.
- **Peak meter** with true peak and RMS of each channel.
- **Loudness** with LUFS-M, LUFS-S and LUFS-I of the part you are listening to.

<p align="center">
  <img src="docs/screenshots/9-correlation.png" width="155" alt="Phase correlation at each frequency">
  <img src="docs/screenshots/10-goniometer.png" width="155" alt="Goniometer">
  <img src="docs/screenshots/11-stereo-scope.png" width="155" alt="Stereo scope">
  <img src="docs/screenshots/12-peak-meter.png" width="155" alt="Peak meter of the two channels">
  <img src="docs/screenshots/13-loudness.png" width="155" alt="Live LUFS-M, LUFS-S and LUFS-I">
</p>

The graphs always show the original sound of the track, before the headphone correction.

### Hear it on corrected headphones

Every pair of headphones colours the sound. Pick yours from about 9000 models and Xena equalizes the playback towards a reference curve, with the profiles of [AutoEq](https://github.com/jaakkopasanen/AutoEq). One tap turns the correction on and off, to compare. Your favorites work offline.

The filters are computed in double precision, and lossless files stay in floating point from the decoder to the output, corrected or not: nothing is cut to 16 bits on the way.

## And it is a complete player

<img src="docs/screenshots/14-search.png" width="240" align="right" alt="Search from the top folder: an album and a track found in the subfolders, with the folder of the track">

**Search in all the subfolders.** Type a few letters and Xena looks through the whole tree of the server, showing where each result is; a track found plays inside its album.

Queue, shuffle, repeat, cover art, playback with the screen off, controls in the notification and on the lock screen. When you open it again, the last track is where you left it.

<br clear="right">

## Getting started

1. Download `Xena.apk` from the [latest release](https://github.com/elnathproject/Xena/releases/latest) and open it on the phone. Android asks to allow installing apps from that source. New versions install over the old one and keep the settings. From version 0.13.3 the app has a new identifier, `com.alessandrociccarelli.xena`, so Android sees it as a different app from versions up to 0.13.2: uninstall the old version first and set up the server connection again.
2. Choose where your music is: a server or a folder of the phone.
3. For a server, enter its address and your access details, or import them from `rclone.conf`. **Test the connection** tells you if they work. For S3, a key that can only read and list the bucket is enough.

The [user guide](docs/guide.md) explains every function, including [the certificate of a server at home](docs/guide.md#a-server-at-home-with-its-own-certificate).

## Private by design

Xena talks to your server and, for the headphone profiles, to GitHub. Nothing else, and always over HTTPS. Keys and passwords are encrypted on the phone with the Android Keystore. Your music is never sent anywhere.

## More

- [User guide](docs/guide.md)
- [How it works and how to build it](docs/development.md)
- [Releases](https://github.com/elnathproject/Xena/releases)

**Credits.** The headphone profiles are the work of [AutoEq](https://github.com/jaakkopasanen/AutoEq) by Jaakko Pasanen and its contributors (MIT license), built on the measurements of independent reviewers such as oratory1990, crinacle and Rtings. If the correction is useful to you, that project deserves a star. The size and the window of the spectrum's FFT follow [Open Spectrum Analyzer](https://github.com/hamelatoire-plugins/open-spectrum-analyzer) (GPL-3.0-or-later). WavPack files are decoded by the Java decoder of Peter McQuillan (BSD license).

**License.** GPL-3.0-or-later, see [LICENSE](LICENSE).

The albums in the images are invented, and their music is made of generated tones and noise.
