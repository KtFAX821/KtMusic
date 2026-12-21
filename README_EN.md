# KtMusic

[中文](README.md) | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

An Android music player built with **Jetpack Compose + AndroidX Media3 (ExoPlayer)**, focused on smooth playback, weak-network resilience, and modern lyric effects.

## Features

- **Resilient Audio Pipeline**: Built on Media3 1.5.0 with a unified OkHttp 4.12.0 stack featuring HTTP/2, pure-IP HTTPDNS, parallel multi-CDN racing, and failure cooldown.
- **Network Recovery & Prefetching**: Includes `NetworkCallback` monitoring, tiered error retries with exponential backoff and position restore, and adaptive earlier next-track prefetching.
- **Lock-Screen Track-Switch Guard**: Bypasses throttled fade coroutines when the screen is off and holds a short capped `PARTIAL_WAKE_LOCK` during track transitions to prevent silence.
- **GitHub Releases Update Check**: Silently checks for new releases on launch and prompts with release notes and a direct APK link when an update is available.
- **Persistent Playback Metrics & Diagnostics**: Tracks playback experience score, buffering/error event history, and built-in network self-checks locally.
- **Modern UI & Lyrics**: Jetpack Compose Material 3 interface with syllable-level lyrics and customizable lyric effects.

## Download & Updates

Download the latest signed APK from [GitHub Releases](https://github.com/KtFAX821/KtMusic/releases).

## Build Instructions

1. Open the project in Android Studio (Ladybug or newer) with JDK 17.
2. Put local signing configuration in `local.properties` (ignored by `.gitignore`; **never commit keystores**).
3. Run:
   ```bash
   ./gradlew assembleRelease
   ```

## License & Notices

- Licensed under the [Apache License 2.0](LICENSE).
- Third-party open-source attributions are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and [NOTICE](NOTICE).

## Disclaimer

This project is intended for educational and technical research purposes only and does not host or distribute any audio files. Please respect music copyrights and support official streaming services.
