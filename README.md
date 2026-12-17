<p align="center">
  <img src="assets/icon.svg" width="96" height="96" alt="Listen icon">
</p>

<h1 align="center">Listen</h1>

<p align="center">
  Save YouTube videos and SoundCloud tracks as audio and listen offline. No account, no API keys.
</p>

<p align="center">
  <a href="https://github.com/Ember2819/yt-listen/releases/latest"><img src="https://img.shields.io/github/v/release/Ember2819/yt-listen?style=flat-square&color=333d4b" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-333d4b?style=flat-square" alt="Android 8.0+">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-333d4b?style=flat-square" alt="MIT license"></a>
</p>

---

## Features

- Search YouTube videos and channels, and follow channels in your library
- Play and download music straight from SoundCloud: share, paste or copy a link to a track, set or artist. Tracks SoundCloud doesn't stream freely (Go+, DRM-protected or blocked in your region) are found on YouTube instead
- Open Spotify and Pandora links (songs, albums, playlists and artists) the same way: each song is found on YouTube, so you can play it or save it offline
- Search itself only searches YouTube
- Downloads audio to your device for offline playback
- Connect a Navidrome or Subsonic server in **Settings → Navidrome** to unlock its own tab. Browse albums, artists and playlists, search your server, or shuffle the whole collection
- Open **Navidrome → Mixes** for a random selection, favourites, most-played albums or recent additions. Refresh for a new mix, play it immediately or save it as a playlist on your server. Mixes use only your server’s songs
- Home shortcuts for recent listening and playlists, with filters for favourites, playlists and offline tracks
- A live frequency spectrum in Now playing, drawn from playback audio without microphone access
- Turn on **Settings → Appearance → Dither accents** for a pixel halo around the cover, shading under the spectrum and textured fades on Home and above the bottom bar. Adjust the strength with **Dither intensity**
- Nine colour palettes in System, Light, Dark or Black mode. In **Settings → Appearance**, choose your own photo or a built-in wallpaper and adjust blur from 0 to 100%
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

Listen is not affiliated with or endorsed by YouTube, Google, Spotify, SoundCloud or Pandora. Audio comes only from YouTube and, for SoundCloud links, from SoundCloud's public streams; it never bypasses Go+ or DRM. It never streams or downloads audio from Spotify or Pandora: it reads a link's song titles and plays matching uploads from YouTube. Use it only for content you have the right to download.

## License

[MIT](LICENSE)
