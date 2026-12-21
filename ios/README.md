# Listen for iOS

Listen 1.9 runs on arm64 iPhones and iPads. The app, widget and share extension target **iOS 15.0**. That includes the iPhone 6s on iOS 15.8.8. The iOS code and build workflow live on `ios-port`.

## Install or update

1. Open a successful [iOS build on ios-port](https://github.com/Ember2819/yt-listen/actions/workflows/ios.yml?query=branch%3Aios-port) and download the **ipa** artifact. Extract the ZIP to get `Listen-1.9.0.ipa`.
2. On a device with [TrollStore](https://github.com/opa334/TrollStore), open the IPA in TrollStore and choose **Install**. Install over the existing app to keep your library.
3. For songs that failed on an older build, open **Library → Downloads → Failed → Retry all**. You can also retry an individual song in Search or from a shared link.

**Settings → Updates** checks GitHub releases for an IPA. Tap **Download IPA** and choose TrollStore in the share sheet, or save to Files and select the IPA in TrollStore.

## Listen and save

- Open **Library → Playlists → Import link** to preview a public or unlisted YouTube or YouTube Music playlist. Turn on **Download audio** for offline listening. Otherwise tracks stream when played.
- Tap **Lyrics** in Now Playing. Tap a timed line to seek. Public songs use LRCLIB and Navidrome songs use your connected server.
- In **Settings → Library backup**, export or merge an Android-compatible `.listen` archive. Sign in to the original server for restored Navidrome songs. Audio and account details stay on your device.
- Add the Listen widget to your Home Screen. Tap the small widget to play or pause. Larger sizes also show artwork and skip controls. Controls open Listen.
- Enable **Haptic bass** in Playback settings for foreground feedback on supported iPhones. Streaming HLS does not supply audio to the beat detector.

- Search YouTube for videos and channels. Tap a result to play, or use **+** to save it. Follow channels and optionally download new uploads.
- Paste a music link in Search, or choose **Listen** in the iOS share sheet and open the app after sending. Spotify and Pandora links use YouTube matches. Public SoundCloud audio plays directly where available. Restricted tracks fall back to a YouTube match.
- Use **Home → Offline** for saved songs. **Library → Downloads** shows progress and lets you pause, resume or retry. Two songs can transfer at a time. If iOS suspends the app, queued work resumes when you reopen it. Some sources require restarting an interrupted transfer.
- Use **Settings → Navidrome** to connect a Navidrome or Subsonic server. Browse and search the server, shuffle, build mixes, save a mix to the server as a playlist, or download music for offline use. Private songs are omitted from public playlist links.
- Choose from fifteen palettes (grouped into Muted and Bright), four display modes, built-in wallpapers or a photo in **Settings → Appearance**. The visualizer, dither accents, wallpaper blur and light effects are adjustable separately.
- Use the queue, shuffle, repeat, speed, sleep timer and lock-screen controls during playback. The app records listening stats locally.

Use HTTPS for your music server. Local network access may require permission on the phone. Listen saves the sign-in in the device Keychain when available, with a protected file excluded from backups as a fallback. Servers that reject token authentication may require a reversibly encoded password. Disconnecting clears the sign-in and keeps downloaded music.

Use Listen only for audio you have the right to download. The YouTube resolver uses native Swift clients, with Piped and Invidious as fallbacks. Public instances and available formats vary. SoundCloud imports skip encrypted audio and previews. On iOS, streaming HLS does not support the playback audio tap used for the spectrum, normalization and silence detection. Downloaded AAC and MP3 files can use the tap.

## Older phones

Light effects starts on for 2 GB devices such as the iPhone 6s. It reduces the spectrum to 20 frames per second and simplifies animation. The spectrum uses playback audio without microphone access. Analysis pauses when the player is covered, paused or in the background, and when Low Power Mode or Reduce Motion is active. Artwork is downsampled, wallpaper processing is capped at 480 pixels on its long side, and the downloader writes audio to disk in chunks.

## Test and build

Run from `ios/` with Swift 5.9 or later. The first command uses offline fixtures. The other commands access public services.

```sh
swift test
LISTEN_LIVE=1 swift test --filter SoundCloudTests/testLive
swift run ListenSmoke --download aqz-KE-bpKQ
swift run ListenSmoke
```

The full smoke test checks public backends independently, so a single unavailable instance pool can fail it even when the main download path works. The download check fetches the entire audio file and deletes the test copy.

For a device build on macOS, run from `ios/` with Xcode installed.

```sh
brew install xcodegen ldid
xcodegen generate
xcodebuild -project Listen.xcodeproj -scheme Listen -configuration Release -sdk iphoneos \
  -destination 'generic/platform=iOS' -derivedDataPath build ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
APP=build/Build/Products/Release-iphoneos/Listen.app
ldid -SListenShare/ListenShare.entitlements "$APP/PlugIns/ListenShare.appex/ListenShare"
ldid -SListenWidget/ListenWidget.entitlements "$APP/PlugIns/ListenWidget.appex/ListenWidget"
ldid -SListen/Listen.entitlements "$APP/Listen"
mkdir -p dist/Payload
cp -R "$APP" dist/Payload/
(cd dist && zip -qry Listen-1.9.0.ipa Payload)
```

The [macOS workflow](../.github/workflows/ios.yml) also verifies the deployment target and architecture of both binaries. It installs the app on an iPhone simulator, serves a generated recording over loopback, rejects a later range with HTTP 403, checks that the next source finishes the transfer, compares the saved file byte for byte, reloads the library and decodes the final audio frames offline. It also saves a short, segmented AAC tone and decodes the resulting M4A file. The verification hook is compiled only for the simulator. Demo screenshots use a separate clean installation. To explore the sample library, launch with `-demo -demoTheme dark` and optionally `-demoScreen nowplaying`, `-demoLightEffects`, or `-demoWallpaper tide -demoAccents`.
