<p align="center">
  <img src="assets/icon.svg" width="96" height="96" alt="Listen icon">
</p>

<h1 align="center">Listen</h1>

<p align="center">
  Save YouTube videos, SoundCloud tracks and videos from X as audio and listen offline. No account, no API keys.
</p>

<p align="center">
  <a href="https://github.com/Ember2819/yt-listen/releases/latest"><img src="https://img.shields.io/github/v/release/Ember2819/yt-listen?style=flat-square&color=333d4b" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-333d4b?style=flat-square" alt="Android 8.0+">
  <a href="docs/DESKTOP.md"><img src="https://img.shields.io/badge/Desktop-Linux-333d4b?style=flat-square" alt="Linux desktop"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-333d4b?style=flat-square" alt="MIT license"></a>
</p>

---

## Features

- Run the same library, player, search and settings on [Linux desktop](docs/DESKTOP.md). Control playback with your keyboard or the system media controls
- Pair with **Settings → Device sync** to merge saved tracks, playlists, channels, play history and listening stats over your local network. Show a one-time QR code on one device and scan it with the other
- Search YouTube videos and channels, and follow channels in your library. Edit a recent search, remove it individually or clear the list
- Search saved playlists and channels in **Library**. Open a playlist’s menu to pin it to the top or add its tracks to the queue in saved order. Pinned playlists with tracks also come first in Home shortcuts
- Use **Find in playlist** to match track titles and channels, and sort by title, channel or duration. Play and shuffle use the visible tracks. The saved order stays the same
- Choose **Download playlist** to queue missing audio for the whole playlist, including tracks hidden by a search. Check the count before confirming. Tracks you add later need a separate download
- Import public or unlisted YouTube and YouTube Music playlists from **Library → Playlists → Import link** or share a link to Listen. Preview the track count and choose whether to download the audio. New tracks stream by default
- Open **Now playing → Lyrics** for free synced or plain lyrics. Tap a timed line to seek. Listen looks up the song on LRCLIB when you open the view. Songs on your Navidrome server use only that server
- Jump around long mixes and podcasts by chapter. **Now playing** parts the seek bar where chapters start and names the one playing. Tap the name to see them all. They come from YouTube’s own chapters or a tracklist with times in the description, and downloads keep them offline
- Add the resizable **Listen** player widget from your Android launcher for artwork and playback controls
- Ask Android Auto to play a saved song, artist or playlist by name. A general play request resumes your queue
- Use **Settings → Library backup** to export a compressed `.listen` file or merge one into your library. It includes tracks, favourites, ordered playlists, saved channels and per-track play history. Audio, playlist pins and sign-in details stay on the device
- Play and download music straight from SoundCloud: share, paste or copy a link to a track, set or artist. Tracks SoundCloud doesn't stream freely (Go+, DRM-protected or blocked in your region) are found on YouTube instead
- Browse a YouTube channel’s past streams under **Livestreams** and play or save them like any video. Tune in while a stream is on, go back up to an hour where the channel allows it, and return with **Go to live**. A stream can be saved once it has ended
- Open someone’s videos and past livestreams on X: choose **X** in Search and enter their username. Play them, save them for offline or follow the account like a YouTube channel. Links to posts, livestreams and accounts open too. You see what X shows visitors who aren’t signed in, so private accounts, sensitive posts and some older posts are missing
- Open Spotify and Pandora links (songs, albums, playlists and artists) the same way: each song is found on YouTube, so you can play it or save it offline
- The main Search tab searches YouTube, and opens X accounts by username. Library filters work offline
- Connect a Navidrome or Subsonic server in **Settings → Navidrome** to unlock its own tab. Browse albums, artists and playlists, search your server, or shuffle the whole collection
- Update the destination device to Listen 1.11.0 or later before restoring a Navidrome backup made with 1.11.0. Older versions can skip server songs and their playlist entries
- Use **Link older songs** during import only for backups from the connected account. For a mixed backup, leave it off. Connect to each song’s original server with the same username and choose **Link server account** from the song’s menu. Downloaded songs still play offline
- Open **Navidrome → Mixes** for a random selection, favourites, most-played albums or recent additions. Refresh for a new mix, play it immediately or save it as a playlist on your server. Mixes use only your server’s songs
- Home shortcuts for recent listening and playlists, with filters for favourites, playlists and offline tracks
- **Rediscover** on Home brings back up to ten saved tracks you’ve played at least three times and last heard four or more weeks ago. It appears once three tracks qualify and leaves unfinished tracks in Continue listening
- A live frequency spectrum in Now playing, drawn from playback audio without microphone access
- Turn on **Settings → Playback → Haptic bass** to feel kick drums and bass lines as vibrations, at your media vibration strength
- Turn on **Settings → Appearance → Dither accents** for spectrum bars that dissolve into pixels, textured playback bars that dissolve into a dithered playhead, and dithered fades on Home and above the bottom bar. Adjust the strength with **Dither intensity**
- Fifteen colour palettes in System, Light, Dark or Black mode. In **Settings → Appearance**, choose your own photo or a built-in wallpaper and adjust blur from 0 to 100%
- Pick **Arcticons** in **Settings → Appearance → App icon** for a white-outline launcher icon. For launchers with a custom icon picker, use the [transparent PNG](assets/icon-arcticons.png)
- Background playback with lock-screen and notification controls
- Tap **View queue** after adding tracks. **Clear up next** removes only the tracks after the current one. Shuffle, repeat and the queue position survive a restart
- Choose **Save queue as playlist** to keep songs in listening order, including tracks already played. Each song appears once, at its first position. Listen skips tracks you removed from your library unless you queue them again. Saving leaves playback unchanged and starts no downloads
- Set a sleep timer for a duration or choose **End of track**. Skipping the selected track cancels the end-of-track timer
- Several extraction backends with automatic fallback: NewPipe Extractor, Piped, Invidious, yt-dlp
- Built-in updates from GitHub Releases

## Install

### Linux

Download the Linux x86-64 archive or Debian package from the [latest release](https://github.com/Ember2819/yt-listen/releases/latest). Both include Java, FFmpeg and yt-dlp. Extract the archive and run `Listen/bin/Listen`. Run `Listen/menu.sh` to add it to your app launcher. Your library is stored separately in `~/.local/share/listen` by default. See the [desktop guide](docs/DESKTOP.md) for shortcuts, requirements and build instructions.

### Android

Download the APK for your device from the [latest release](https://github.com/Ember2819/yt-listen/releases/latest). Most phones need `arm64-v8a`.

The app checks for updates on its own after that. Go to **Settings → Updates** to check manually.
If an update finishes downloading in the background, return to Listen to confirm the install. Choose **Later** to dismiss it.

## Sync a phone and a computer

Use builds that include **Device sync** on both devices. Connect them to the same local network. Ethernet and Wi-Fi can be used together if the devices can reach each other.

1. Open **Settings → Device sync → Show QR code** on the computer. You can also press **Ctrl+D** to open Device sync.
2. On the phone, open **Settings → Device sync → Scan QR code**. Allow camera access when asked. Either device can also read a QR image.
3. Keep both views open until both show **Sync complete**. The exchange works in both directions. Repeat it whenever you want to sync again.

**Keep the code private.** Anyone on the network with the code can exchange data with you. Removals can delete downloaded copies, and clearing stats applies to both libraries. Export a [library backup](#features) first if you want a separate copy of your saved tracks and playlists. Audio, settings, sign-ins and the current queue stay local. [See all sync rules and troubleshooting](docs/DESKTOP.md#device-sync).

## Build

Install JDK 17 and Android SDK Platform 36. Run `./gradlew :app:assembleDebug` to build the debug APKs, or include the offline tests and Android lint in the same run.

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

The debug build installs as a separate app (`dev.ytlisten.debug`) next to a release build. Tests that contact live providers are skipped unless you set `YTLISTEN_LIVE=1`.

### Verifying a release build

Run `./gradlew :app:assembleProbe` to check code and resource shrinking with the debug signing key. The probe build installs as `dev.ytlisten.probe`. Each build produces separate APKs for arm64-v8a, armeabi-v7a and x86_64 under `app/build/outputs/apk/`.

See [docs/RELEASING.md](docs/RELEASING.md) for signed release builds and [ARCHITECTURE.md](ARCHITECTURE.md) for how the code is organized.

## Disclaimer

Listen is not affiliated with or endorsed by YouTube, Google, Spotify, SoundCloud, Pandora or X. Use it only for content you have the right to download.

## License

[MIT](LICENSE)
