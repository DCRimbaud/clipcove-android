# ClipCove

[![Android CI](https://github.com/DCRimbaud/clipcove-android/actions/workflows/android-ci.yml/badge.svg)](https://github.com/DCRimbaud/clipcove-android/actions/workflows/android-ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/DCRimbaud/clipcove-android?include_prereleases)](https://github.com/DCRimbaud/clipcove-android/releases)

ClipCove is a local-first Android media downloader for **Douyin**, **Xiaohongshu**, and **X (Twitter)**. Paste a share link and save public videos, image galleries, audio, and animated media directly to your device. There is no backend service: history, favorites, settings, and download tasks stay on the phone.

> ClipCove is not affiliated with Douyin, ByteDance, or Xiaohongshu. Only download content you have the right to save, and follow local law and platform terms.

## Features

- Douyin, Xiaohongshu, and X (Twitter) share text and status links
- X multi-photo galleries, highest-quality MP4 video choices with original audio, and silent `animated_gif` loops
- Video, original gallery image, audio, and Live Photo downloads
- Xiaohongshu original-file priority via `originVideoKey`, with transparent transcoded fallback metadata
- Download-quality selection with resolution, size, bitrate, and watermark-risk labels
- Explicit original-image, batch-gallery, Live Photo, soundtrack, and cover downloads
- Full normalized captions, author handles, hashtags, locations, counters, soundtrack metadata, and source links
- Download search, status filters, and confirmed cleanup for completed tasks
- Favorites search and one-tap source-link copying
- Optional auto-parse when a share link is sent to ClipCove
- Resumable downloads with single-task and queue-wide pause, continue, retry, and aggregate foreground progress
- Local favorites and history that retain source URLs for reliable re-resolution
- Versioned backup export and restore, including legacy backup compatibility
- Sanitized local parser diagnostics and manual GitHub release checks
- Direct GitHub in-app updates with four-way Range resume, live speed, SHA-256, package, version, and signing-certificate verification
- Clear-all data control and configurable release signing
- Live Photo and audio merging with FFmpeg
- Built-in WiFi transfer server for moving files to a computer
- Complete English and Simplified Chinese UI with follow-system and in-app language switching
- Refined dark Jetpack Compose UI with restrained motion, press feedback, and animated progress states
- Android 7.0+ support (minSdk 24)

## Download Mirrors

- [GitHub Releases](https://github.com/DCRimbaud/clipcove-android/releases) is the canonical source for source code, releases, security advisories, and issue tracking.
- [Gitee mirror](https://gitee.com/a917947622/clipcove-android) is a read-only manual mirror for users in mainland China. It is not the source of truth; mirror lag or missing assets may occur.
- The in-app updater always connects directly to GitHub and does not probe or switch through mirrors.

## Tech Stack

- Kotlin, Jetpack Compose, Material 3
- ViewModel, StateFlow, Koin
- OkHttp, Coil, Media3
- Chaquopy with Python 3.12
- ffmpeg-kit
- Multi-module Android Gradle build

## Architecture

```text
app/                   Application shell, navigation, DI, platform adapters
core/
  model/               Typed media models and parse results
  designsystem/        Theme and shared Compose components
  ui-resources/        Shared English and Simplified Chinese UI strings
  common/              Diagnostics contracts and sanitization
data/
  douyin/              Douyin parser port and JSON mapper
  xhs/                 Xiaohongshu parser port and SSR mapper
  twitter/             X/Twitter status port and syndication mapper
  download/            Download task state machine
  history/             Local history
  favorites/           Local favorites
  merger/              FFmpeg merge port
  transfer/            WiFi transfer server
  settings/            Settings
  update/              GitHub Releases update adapter
feature/
  home/                Home, parse result, history
  downloads/           Download manager
  favorites/           Favorites
  settings/            Settings
```

Dependencies flow from `feature` to `core:model` and data-layer ports. Concrete platform implementations are assembled in `app`. Platform JSON is isolated in data mappers; UI code consumes typed `MediaInfo`, `VideoCandidate`, and `ParseFailure` values. See [Architecture](docs/ARCHITECTURE.md) for the dependency rules and extension points.

## Build Requirements

- JDK 17
- Android SDK 34
- Python 3.12 with `pip`
- Windows, macOS, or Linux

Chaquopy reads `PYTHON_EXE` when set. Otherwise it invokes `python` from `PATH`.

### Windows

```powershell
$env:JAVA_HOME = "C:\path\to\jdk-17"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$env:PYTHON_EXE = "C:\path\to\python.exe"

# Create local.properties once and adjust the SDK path.
Set-Content local.properties 'sdk.dir=C\:\\Android'

.\gradlew.bat lintDebug testDebugUnitTest assembleDebug
python tools\check_comments.py
```

### macOS / Linux

```bash
export JAVA_HOME=/path/to/jdk-17
export PATH="$JAVA_HOME/bin:$PATH"
export PYTHON_EXE=python3
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew lintDebug testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## Test

```powershell
.\gradlew.bat lintDebug testDebugUnitTest assembleDebug
python tools\check_comments.py
python tools\smoke_network.py
```

`tools/smoke_network.py` performs optional live-network smoke tests. Platform rate limits, network policies, or expired share tokens can make it fail, so it is not part of normal CI.

## Installation

```bash
adb install -r app-debug.apk
```

Package ID: `io.github.dcrimbaud.clipcove`.

Versions before `1.0.2` used a different package ID. Uninstall the old test build before installing ClipCove.

## Limitations

- Douyin and Xiaohongshu APIs, anti-bot checks, and SSR data structures change frequently.
- Xiaohongshu `xsec_token` values expire, so old share links must be copied again.
- Anonymous parsing may hit rate limits or verification challenges.
- X/Twitter support only covers public statuses available through the public syndication endpoint; protected, login-only, age-gated, or removed posts show an explicit login/permission-required error. X's `animated_gif` media is a silent MP4 loop, while real videos retain their original audio.
- In-app updates require a network that can reach GitHub directly, such as a VPN connection where GitHub is otherwise blocked.
- Current GitHub release artifacts use debug signing. Configure your own release keystore before production distribution.
- Android always displays a final system installation confirmation; ordinary apps cannot silently install updates.
- ClipCove does not provide account login, bulk scraping, proxy pools, or commercial collection features.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Quality gate](docs/QUALITY.md)
- [Release and signing](docs/RELEASE.md)
- [Privacy](docs/PRIVACY.md)
- [Changelog](CHANGELOG.md)

## Security and Compliance

- Never publish cookies, `xsec_token` values, phone numbers, LAN addresses, or private keys in issues or screenshots.
- Report vulnerabilities privately as described in [SECURITY.md](SECURITY.md).
- ClipCove is intended for personal study and interoperability research. Users are responsible for copyright, platform terms, and local law.

## Contributing

Bug reports, compatibility fixes, and tests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

## License

Original ClipCove source code is released under the **MIT License**. See [LICENSE](LICENSE), [NOTICE](NOTICE), and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Third-party components keep their own licenses. In particular, `app/src/main/python/douyin/abogus.py` remains **GPL-3.0**, `ffmpeg-kit-min` and FFmpeg libraries remain **LGPL-3.0**, and Chaquopy is MIT. Because the Android APK imports and bundles the GPL-3.0 component, distributing the combined APK must comply with GPL-3.0 for that combined work; replacing that component would be required before offering the whole APK under only permissive terms.
