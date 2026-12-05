# Xena

An Android music player that streams a personal music collection straight from an S3-compatible bucket (built for [Cubbit](https://www.cubbit.io/), works with any S3 service), with no server in between. Browse the bucket's folders and play a whole folder from start to finish, also with the screen off.

License: GPL-3.0-or-later (see `LICENSE`). The app's interface is in Italian.

## Why

There was no free and open-source Android music player that talks to S3 directly. The alternatives tried before writing Xena all fell short: rclone-based apps play one track at a time and stop at the end of each track; serving the bucket over WebDAV to another player works but needs two apps and a server to start every time; popular players such as VLC or Musicolet do not read S3 or WebDAV at all.

## Features (version 0.2)

- **Settings:** endpoint, region, bucket, starting folder, access key and secret key, typed in or imported from an `rclone.conf` file (sections with `type = s3`). The bucket can be picked from a drop-down list fetched from the server (`ListBuckets`, run automatically after an import) or typed in by hand when the keys are not allowed to list buckets. After an import the app offers to delete the file, which holds the keys in clear text. A button tests the connection.
- **Folder browsing:** tap a folder to open it; go up with the «Cartella superiore» row at the top of the list, the back button or the breadcrumb chips. The app reopens the last folder you visited. Tapping the title in the player opens the folder of the track that is playing. Names are sorted naturally (`2 - …` before `10 - …`), ignoring case and accents. Only mp3, flac, m4a, ogg, opus and wav files are listed; hidden files and macOS `._*` files are skipped.
- **Play this folder:** all the tracks of the folder in order; tapping a track starts from it and carries on with the following ones.
- **Background playback** with controls in the notification and on the lock screen; playback pauses when headphones are unplugged.

## How it works

- **Listing:** `ListObjectsV2` with `delimiter=/`, following the pagination past 1000 items.
- **Tracks:** presigned URLs (SigV4, `UNSIGNED-PAYLOAD`) created when each track is opened, by a Media3 `ResolvingDataSource`. A signature is valid for one hour, so it is always fresh, even during long listening sessions and on every seek.
- **SigV4 signing:** a small implementation of its own (`s3/SigV4.kt`) instead of the full AWS SDK, checked in the unit tests against the official AWS test vectors.
- **Addressing:** path style (`https://endpoint/bucket/key`) by default, virtual-host style as an option. Keys are encoded segment by segment in UTF-8, so names with spaces, accents and apostrophes work.
- **Credentials:** the keys are encrypted with AES-GCM and a key kept in the Android Keystore (`data/ConfigStore.kt`). They never appear in logs, error messages or `toString()`. Android backup is disabled.
- **Network and privacy:** the app only contacts the configured endpoint, over HTTPS. No analytics, ads or third-party services.
- **Dependencies:** AndroidX Media3 (ExoPlayer, MediaSession), AndroidX Core and Activity, all Apache-2.0.

Requires Android 8.0 (API 26) or later.

## Building

GitHub Actions (`.github/workflows/build.yml`) runs on every push to `main`: it runs the unit tests, then builds a release APK signed with the project's fixed key and attaches it to the run (artifact «Xena»). Pushing a `v*` tag also publishes a release with the APK.

The signing key is stored in the repository secrets `XENA_KEYSTORE_BASE64` (a base64-encoded PKCS#12 file with the alias `xena`) and `XENA_KEYSTORE_PASSWORD`. Forks need their own key: without these secrets the workflow stops before building. Keep a backup of the key: if it is lost, new versions can no longer be installed over the old ones (the app has to be uninstalled and set up again).

To build locally, run `./gradlew assembleDebug` (JDK 17 and the Android SDK are needed).

## Installing

Download `Xena.apk` from the latest release and open it on the phone; Android asks to allow installing apps from that source. New versions signed with the same key install over the previous one and keep the settings.
