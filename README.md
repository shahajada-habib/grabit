# Grabit

An open-source downloader for videos, audio and files. Paste a link, pick a quality, download.

Grabit is a friendly front end for [yt-dlp](https://github.com/yt-dlp/yt-dlp) and ffmpeg, so it works with
the 1000+ sites yt-dlp supports (YouTube, Facebook, Instagram, TikTok, X, Reddit, Vimeo and more) plus plain
file links.

> **Status: early prototype.** Android only for now. A Windows version is planned.

## Features

- Paste a link and download as **Video** (480p up to 4K, merged to MP4) or **MP3**
- Progress, ETA and cancel for every download
- Saves to `Downloads/Grabit` (no storage permission needed)
- **Background downloads**: a foreground service with a progress notification keeps downloads running with
  the screen off or the app closed, and posts a notification when a file is saved
- **yt-dlp stays fresh**: the app updates yt-dlp automatically at most once a day when opened (and never
  while a download is running). There is also a manual update button, because sites change often and the
  yt-dlp bundled in the APK goes stale

## Not done yet

- Share-to-Grabit, playlists, a download queue, resume after restart, a list that survives closing the app
- Windows desktop app
- Only YouTube and direct links have been tested so far

## Requirements

- Android 10 (API 29) or newer

## Build

You need [Flutter](https://docs.flutter.dev/get-started/install) and the Android SDK.

```powershell
flutter pub get
flutter test
flutter build apk --release --split-per-abi
```

APKs are written to `build/app/outputs/flutter-apk/`. Use the `arm64-v8a` build for most phones.

How it works: the Flutter UI (`lib/`) talks to Kotlin over a platform channel
(`android/app/src/main/kotlin/com/grabit/grabit/MainActivity.kt`), which runs yt-dlp and ffmpeg through
[youtubedl-android](https://github.com/JunkFood02/youtubedl-android).

## Legal

Grabit is meant for downloading content you have the right to download: your own videos, public-domain or
Creative Commons media, or anything else you are allowed to save for personal use. You are responsible for
following copyright law and each site's terms of service. Grabit does not and will not bypass DRM.

## License

[GPL-3.0](LICENSE). Grabit uses youtubedl-android (GPL-3.0) and yt-dlp (Unlicense).
