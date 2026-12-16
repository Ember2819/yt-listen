# Listen for iOS

A native SwiftUI port of the Android app, for iPhone and iPad on **iOS 15 or later** (iPhone 6s and up),
installed as an `.ipa` with [TrollStore](https://github.com/opa334/TrollStore).

## Install

1. Download `Listen-<version>.ipa` from the iOS workflow's artifacts or a release.
2. Open it with TrollStore (Share → TrollStore, or "+" → Install IPA File).

Updates: Settings → Updates checks the configured GitHub repository for a release with an `.ipa`
asset and hands it to TrollStore (`apple-magnifier://install?url=…`), which keeps your library.

## Layout

| Folder | What |
| --- | --- |
| `Listen/Core` | Foundation-only extraction core: InnerTube (IOS / ANDROID_VR / VISIONOS player clients), Piped, Invidious, Spotify / SoundCloud / Pandora link matching, GitHub releases. Builds and tests on Linux. |
| `Listen/Engine` | AVPlayer engine with an `MTAudioProcessingTap` (spectrum for the visualizer, loudness normalisation, skip silence), downloads in ranged chunks, JSON stores, image cache, demo data. |
| `Listen/UI` | The SwiftUI screens, styled like the Android app: Geist type, slate palettes, Bayer dithering, expressive shapes, floating pill nav. |

## Battery

- The FFT runs only while Now Playing is visible, the app is in the foreground and music plays.
- Position updates run at 4 Hz on Now Playing, 1 Hz for the mini player and not at all in the background.
- Dithered images are rendered once and cached; nothing is drawn per frame except the visualizer and seek-bar wave, capped at 30 fps.
- Low Power Mode, Reduce Motion and **Settings → Light effects** (on by default on 2 GB phones like the 6s) stop continuous animation.
- Streams are only AAC/MP3 (which the hardware decoder handles), never Opus.

## Build

CI (`.github/workflows/ios.yml`) does all of this on a macOS runner:

```sh
brew install xcodegen ldid
cd ios
swift test                      # core tests (also runs on Linux)
xcodegen generate
xcodebuild -project Listen.xcodeproj -scheme Listen -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' -derivedDataPath build ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
ldid -SListen/Listen.entitlements build/Build/Products/Release-iphoneos/Listen.app/Listen
mkdir Payload && cp -R build/Build/Products/Release-iphoneos/Listen.app Payload/ && zip -qry Listen.ipa Payload
```

Launch with `-demo` (plus `-demoScreen nowplaying|library|settings|stats|channel|playlist|search|queue`
and `-demoTheme light|dark|black`) to see a sample library without a network.
