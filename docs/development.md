# How Xena works

[← Back to the README](../README.md)

Kotlin, AndroidX Media3 (ExoPlayer) and OkHttp, without the AWS SDK. The paths below start from `app/src/main/java/com/ciccarelli/xena/`.

## Sources and network

- **Sources:** all of them sit behind one small interface (`source/Source.kt`): list a folder, give the address of a track. Keys are always relative to the root of the source, so browsing, sorting and playback do not depend on the protocol. Each queued track carries where it comes from (`r:`, `d:` or `p:` before the key, `data/Paths.kt`), and the playback service builds its address only when it opens it.
- **S3 listing:** `ListObjectsV2` with `delimiter=/`, following the pagination past 1000 items.
- **S3 tracks:** presigned URLs (SigV4, `UNSIGNED-PAYLOAD`) created when each track is opened, by a Media3 `ResolvingDataSource`. A signature is valid for one hour, so it is always fresh, even during long listening sessions and on every seek.
- **SigV4 signing:** a small implementation of its own (`s3/SigV4.kt`) instead of the full AWS SDK, checked in the unit tests against the official AWS test vectors.
- **Addressing:** path style (`https://endpoint/bucket/key`) by default, virtual-host style as an option. Keys are encoded segment by segment in UTF-8, so names with spaces, accents and apostrophes work.
- **WebDAV listing:** `PROPFIND` with `Depth: 1` (`webdav/WebDav.kt`), sent with OkHttp because Android's `HttpURLConnection` does not allow that method. Only the last segment of each `href` is used, so full URLs, absolute paths and relative paths all work; tested with responses in the style of Nextcloud, Apache and rclone.
- **WebDAV tracks:** plain HTTPS reads with range requests and Basic authentication. The password travels only in the `Authorization` header added when the track is opened, never in the track URI. Plain `http://` is refused, so the password is never sent in clear text.
- **Personal certificate:** one rule (`net/PinnedTrust.kt`) for the three ways Xena reaches the server: OkHttp for the WebDAV listing and for playback, `HttpsURLConnection` for the S3 requests and the downloads. The system verification comes first; only when it fails, with the switch on and only for the host of the source, the connection is accepted if the certificate presented by the server is the saved one, byte for byte (SHA-256 of the whole certificate), and the saved certificate is still valid. The host name check follows the same rule: the standard check, then the saved certificate for the host of the source only. A different certificate is refused, with its new fingerprint; nothing is updated without a new **Test the connection** and a confirmation. The rule is set on each connection, never as the default of the app: AutoEq and any other host keep the system trust only, and a redirect to another host does not carry the personal certificate. With the switch off nothing changes. When a server redirects a track to another host, OkHttp, which handles playback, does not forward the WebDAV password there.
- **Credentials:** the S3 keys and the WebDAV password are encrypted with AES-GCM and a key kept in the Android Keystore (`data/ConfigStore.kt`). They never appear in logs, error messages or `toString()`. Android backup is disabled.
- **Network and privacy:** the app contacts the configured server (to browse, play and download) and, for the headphone correction, `raw.githubusercontent.com` (the AutoEq list at every start, a profile when one is chosen), always over HTTPS; plain `http://` stays refused, also with a personal certificate. The connections to `raw.githubusercontent.com` always use the system trust only. No analytics, ads or other third-party services.

## Playback

- **AIFF and WavPack:** ExoPlayer reads neither, so Xena adds two extractors (`formats/`). AIFF and AIFF-C are uncompressed: the samples are turned into little-endian PCM, and seeking is exact. WavPack is decoded by the Java WavPack decoder of Peter McQuillan (`com/beatofthedrum/wvdecoder`, BSD license), extended with parts of the WavPack C library so that float and 32-bit files come out bit for bit (its README lists the changes; a unit test compares the decoded samples with those that were encoded); a seek jumps to the proportional byte position and the decoder restarts at the next block, whose first sample gives the exact time. The headphone correction applies to these formats too.
- **Gapless:** ExoPlayer loads the next track as soon as the current one is loaded to the end; the buffer is larger than its default (up to two minutes or 32 MB), so the next track is on the phone in time also over an unsteady connection. The headphone correction keeps its filter memory from one track to the next, so a continuous recording has no click at the cut. A test on the emulator (`tools/screenshots`) plays a tone cut into three files in each format (WAV, FLAC, MP3, Vorbis, Opus, AAC, AIFF, WavPack) and checks, with a probe of digital silence in debug builds, that there is no silence or underrun between files of the same format. A short pause remains only where the sample rate changes (for example from an Opus file at 48 kHz to a FLAC file at 44.1 kHz), because Android's audio output has to be opened again.
- **Last track:** the playback service saves the queue, the track and the position at every change of track, pause or seek, and every 15 seconds while playing; at the next start it restores them paused, without loading anything until play is pressed.
- **Headphone correction:** the list of models is AutoEq's `results/INDEX.md`, saved on the phone and checked at every start with a conditional request (`If-None-Match`): when it has not changed GitHub answers 304 and nothing is downloaded. The chosen profile (`… ParametricEQ.txt`) is saved whole, so the correction works offline. The filters are the biquads of the «Audio EQ Cookbook» (peaking and shelves with Q, as in AutoEq), computed in double precision per channel (`eq/EqChain.kt`) and recomputed for the sample rate of each track. Two paths: Media3 applies its audio processors, and trims the encoder delay and padding of the lossy formats, only on 16-bit PCM, and drops both when its output is in floating point. So the output is in floating point, the decoders deliver floating point for FLAC and ALAC (`playback/PlaybackService.kt`), and `SoundTap.Sink` sends every PCM without delay or padding, that is the lossless files at any bit depth, to the output as floating point, corrected there; the lossy formats stay 16-bit, corrected by a Media3 audio processor (`eq/EqProcessor.kt`) with a triangular dither. The unit tests check the response on real samples, and the emulator test that the correction changes a 1 kHz tone as the profile says.

## Measurements

- **Track info:** `info/TrackReader.kt` opens the track with the same addresses, trust rule and extractors as playback (`playback/TrackSource.kt`), but outside the player. Format and tags need only the beginning of the file; the tags that ExoPlayer does not read (the ID3 and `LIST INFO` chunks of WAV, the ID3 chunk of AIFF, the APEv2 tag of WavPack) are looked for where they are, without reading the rest. For the statistics the decoder of the phone runs as fast as it can, with float output where it supports it, and the encoder delay and padding are trimmed. The meter (`info/Loudness.kt`) has the test signals of EBU Tech 3341 and 3342 among the unit tests, and the emulator test compares its results with those of ffmpeg (`ebur128`, `astats`) on files of eight formats.
- **Analyzer:** a thin layer around the audio output of the player (`playback/SoundTap.kt`) copies the decoded samples with their times into a ring buffer, only while the analyzer is open, so no microphone permission is needed. The player runs ahead of what is heard: each graph reads the samples of the moment being heard. The spectrum is an FFT of about 170 ms with a Hann window, up to 60 times a second (`spectrum/Spectrum.kt`); correlation, directions and levels read every sample once (`spectrum/StereoMeter.kt`). The live loudness is the same meter as the statistics. The unit tests check levels, channels, speeds and smoothing with known signals, and the emulator test reads a tone of known level with the headphone correction on.
- **Durations in the list:** a listing has no durations, so Xena reads each from the beginning of its file the first time its row appears (`ui/Durations.kt`), skipping the cover art of mp3 and FLAC files, and keeps it on the phone until size or date of the file change.

## Storage on the phone

- **Phone and downloads folders:** the Storage Access Framework (`source/Local.kt`): Xena gets access to the chosen folders only (read, and write for the downloads), kept across restarts, and asks for no permission over the other files of the phone. The access to a folder is given back to Android only when neither setting uses it any more.
- **Downloads:** a foreground service (`download/DownloadService.kt`) downloads one file at a time into `Xena/…` of the downloads folder, writing `….part` and renaming it only when complete. A server track with a local copy plays from the local file. Names are written as Android's storage accepts them (`: ? * " < > | \` become `_`, `.` and `..` segments too), so a listing can never write outside the downloads folder and the ✓ marks still match.

## Tests

- **Unit tests** run at every build: signatures against the official AWS vectors, listings, formats, loudness, spectrum, certificates, translations.
- **On an emulator:** the manual workflow `screenshots.yml` (scripts in `tools/screenshots/`) drives the app against a local WebDAV server with invented albums, compares the statistics with ffmpeg, checks gapless playback, the analyzer and the personal certificate, and takes the images of the README and of the guide.

## Building

GitHub Actions (`.github/workflows/build.yml`) runs on every push to `main`: it runs the unit tests, then builds a release APK signed with the project's fixed key and attaches it to the run (artifact «Xena»). Pushing a `v*` tag also publishes a release with the APK.

The signing key is stored in the repository secrets `XENA_KEYSTORE_BASE64` (a base64-encoded PKCS#12 file with the alias `xena`) and `XENA_KEYSTORE_PASSWORD`. Forks need their own key: without these secrets the workflow stops before building. Keep a backup of the key: if it is lost, new versions can no longer be installed over the old ones (the app has to be uninstalled and set up again).

To build locally, run `./gradlew assembleDebug` (JDK 17 and the Android SDK are needed).

## Translations

The interface is in English (`app/src/main/res/values/`), with an Italian translation used when the phone is set to Italian (`app/src/main/res/values-it/`). A unit test checks that the two have the same texts and placeholders.

## Dependencies

AndroidX Media3 (ExoPlayer, MediaSession, OkHttp data source), AndroidX Core, Activity and RecyclerView, OkHttp, all Apache-2.0. The Java WavPack decoder by Peter McQuillan (BSD license), included in the source. Playback, shuffle, repeat, queue, search, headphone, equalizer and rotation icons from Material Design icons (Apache-2.0). Headphone profiles from AutoEq by Jaakko Pasanen (MIT), downloaded at run time and not included in the app; the measurements come from the sources named next to each model.
