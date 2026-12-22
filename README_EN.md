# KtMusic

[中文](README.md) | [English](README_EN.md)

[![License](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)

A modern Android music player built with Jetpack Compose, featuring dynamic ambient backgrounds, rich lyric effects, and pluggable music sources.

## Screenshots

<p align="center">
  <img src="docs/screenshots/11661.jpg" width="30%" alt="Home" />
  <img src="docs/screenshots/11662.jpg" width="30%" alt="Now Playing" />
  <img src="docs/screenshots/11663.jpg" width="30%" alt="Lyrics" />
</p>

## Features

- **Resilient Audio Pipeline**: Built on Media3 1.5.0 with a unified OkHttp 4.12.0 stack featuring HTTP/2, pure-IP HTTPDNS, parallel multi-CDN racing, and failure cooldown.
- **Network Recovery & Prefetching**: Includes `NetworkCallback` monitoring, tiered error retries with exponential backoff and position restore, and adaptive earlier next-track prefetching.
- **Lock-Screen Track-Switch Guard**: Bypasses throttled fade coroutines when the screen is off and holds a short capped `PARTIAL_WAKE_LOCK` during track transitions to prevent silence.
- **GitHub Releases Update Check**: Silently checks for new releases on launch and prompts with release notes and a direct APK link when an update is available.
- **Persistent Playback Metrics & Diagnostics**: Tracks playback experience score, buffering/error event history, and built-in network self-checks locally.
- **Modern UI & Lyrics**: Jetpack Compose Material 3 interface with syllable-level lyrics and customizable lyric effects.
- **Recently Played (New in v4.3.6)**: Located between *Playlists* and *Artists* in Library, persisting up to **2,500** recently played tracks locally (`mid`-deduplicated, newest first, atomic JSON storage) with the same staggered entrance animation as Search results.
- **Smart Radio**: Endless personalized playback right from the Home screen, combining pluggable radio recall with local lightweight reranking (150-track dedup window, skip/completion/like implicit feedback, artist anti-clustering) and background prefetching for instant start and live cover preview.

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

- The **source code** in this repository is licensed under the [Apache License 2.0](LICENSE) and does not include any audio, lyrics, or third-party service authorizations.
- This is an independent open-source project and is **not affiliated with, endorsed by, or officially connected to** any music streaming platform or its parent company.
- This project does not host, store, or distribute any copyrighted audio or lyric files. All rights to media content belong to their respective copyright holders.
- Do not use third-party copyrighted content or unauthorized service interfaces for commercial, monetized, or unlawful purposes. Please support official licensed music services.
- If any rights holder believes this repository raises copyright or compliance concerns, please open an issue on GitHub and the maintainer will promptly address or remove the relevant content.
