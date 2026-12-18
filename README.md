> **iOS branch** · [Install and build Listen for iPhone and iPad](ios/README.md) · [Download the latest iOS workflow artifact](https://github.com/Ember2819/yt-listen/actions/workflows/ios.yml?query=branch%3Aios-port)
>
> The instructions below cover the Android app. Its current source is on [master](https://github.com/Ember2819/yt-listen/tree/master).

<p align="center">
  <img src="assets/icon.svg" width="96" height="96" alt="Listen icon">
</p>

<h1 align="center">Listen</h1>

<p align="center">
  Save YouTube videos as audio and listen offline. No account, no API keys.
</p>

<p align="center">
  <a href="https://github.com/Ember2819/yt-listen/releases/latest"><img src="https://img.shields.io/github/v/release/Ember2819/yt-listen?style=flat-square&color=333d4b" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-333d4b?style=flat-square" alt="Android 8.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-333d4b?style=flat-square" alt="MIT license"></a>
</p>

---

## Features

- Search YouTube videos and channels, and follow channels in your library
- Open Spotify, SoundCloud and Pandora links (songs, albums, playlists and artists) shared to the app, pasted or copied to the clipboard: each song is found on YouTube, so you can play it or save it offline. Search itself only searches YouTube
- Downloads audio to your device for offline playback
- Background playback with lock-screen and notification controls
- Queue, shuffle, repeat, playlists and a sleep timer
- Several extraction backends with automatic fallback: NewPipe Extractor, Piped, Invidious, yt-dlp
- Built-in updates from GitHub Releases

## Install

Download the APK for your device from the [latest release](https://github.com/Ember2819/yt-listen/releases/latest). Most phones need `arm64-v8a`.

The app checks for updates on its own after that. Go to **Settings → Updates** to check manually.

## Build

Requires JDK 17 and the Android SDK.

```sh
./gradlew :app:assembleDebug
```

The debug build installs as a separate app (`dev.ytlisten.debug`) next to a release build. See [docs/RELEASING.md](docs/RELEASING.md) for signed release builds, and [ARCHITECTURE.md](ARCHITECTURE.md) for how the code is organized.

## Disclaimer

Listen is not affiliated with or endorsed by YouTube, Google, Spotify, SoundCloud or Pandora. It never streams or downloads audio from Spotify, SoundCloud or Pandora: it reads a link's song titles and plays matching uploads from YouTube. Use it only for content you have the right to download.

## License

[MIT](LICENSE)
