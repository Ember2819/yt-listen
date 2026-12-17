# Listen — architecture

Single-module Android app (`:app`, package `dev.ytlisten`). Kotlin, Jetpack Compose, Media3, Room, WorkManager.
No API keys anywhere — everything goes through key-less backends with fallbacks.

## Ownership (two agents work in parallel in the same checkout)

| Area | Paths | Owner |
|---|---|---|
| Contracts | `core/Models.kt`, `core/Contracts.kt`, `core/AppContainer.kt` | orchestrator (ask before changing; additive changes OK — note them in the hand-off) |
| Engine | `core/EngineFactory.kt`, `data/`, `extract/`, `download/`, `playback/`, `update/`, `YtListenApp.kt`, `AndroidManifest.xml` | engine agent |
| UI | `ui/**`, `MainActivity.kt`, `res/font`, `res/drawable` (except launcher icon) | UI agent |
| Build | `gradle/libs.versions.toml`, `app/build.gradle.kts` | either, additive only |

## Toolchain (pinned — do not bump)
AGP 8.13.2, Gradle 8.14.3, Kotlin 2.2.21, KSP 2.2.21-2.0.4, compileSdk/targetSdk 36, minSdk 26, Compose BOM 2025.10.01.
Newer Compose/AndroidX versions require AGP 9 + compileSdk 37; don't upgrade.

Compile check: `./gradlew :app:compileDebugKotlin -q`. Full APK: `./gradlew :app:assembleDebug`.

## Data flow
UI → `AppContainer` (`search`, `library`, `player`, `settings`) → engine.
`library.addVideo()` inserts a Track (QUEUED) and enqueues a WorkManager download job, which
resolves an audio stream through the extractor fallback chain, downloads it to app storage, and updates the row.
`player` is a facade over a Media3 `MediaController` connected to `PlaybackService` (MediaSessionService), so
playback survives screen-off and shows the native media notification / lockscreen / quick-settings player.

## Now playing and appearance
`SpectrumTap` reads decoded PCM between silence skipping and speed adjustment. It timestamps 16 FFT bands for
playback, then `AudioSpectrum` interpolates the levels audible at draw time. The expanded player draws the spectrum
and delayed traces on a Compose Canvas. With the player closed, paused, covered by a player sheet or in the background,
or with animations disabled, the tap only advances its clock. The sample-data activity supplies synthetic levels.

`Settings.ditherAccents` opts the player, Home shelves and dock into extra Bayer textures. It defaults to off.
The theme passes the existing dither intensity to those surfaces only when enabled. The player creates a small
mask from the blurred artwork off the main thread. Bass changes its opacity at draw time using the same spectrum
levels, so the halo stays still when the visualizer is inactive.

`Settings` stores the palette, mode, blur strength and visualizer preference. A picked photo is downsampled to at
most 480 pixels on its longest edge and saved in the app's no-backup directory. The UI shares a bitmap blurred off
the main thread. No persistent access to the original is needed.

## Spotify, SoundCloud and Pandora links
Listen only searches YouTube. A link from another music service is read for its song list (title, artists, length).
SoundCloud tracks then play and download from SoundCloud; every other song is found on YouTube, and nothing is
streamed from, or searched on, the other services. `extract/MusicLinks.kt` finds the first such link in a piece of
text (`MusicLinks.find`, used by the clipboard banner, the share sheet and the search box), and one `MusicLinkSource`
per service reads it, with no login or key:

- `extract/Spotify.kt`: Spotify's public embed page (`open.spotify.com/embed/<kind>/<id>`). Playlists list at most
  their first 100 songs, artists their top 10. Spotify's audio is DRM-protected.
- `extract/SoundCloud.kt`: NewPipeExtractor's SoundCloud service. Sets read up to 100 songs, an artist page their 20
  newest uploads. For matching on YouTube, uploads titled "Artist - Title" are split into artist and title.
- `extract/Pandora.kt`: the catalog data (`window._store`) in Pandora's public song, album, artist and playlist
  pages. Stations are radio, not lists, so they aren't read. Pandora only serves listeners in the US.

SoundCloud tracks have ids of the form `sc.<artist>.<track>` (`SoundCloudId`), next to YouTube's 11-character ids, so
they need no database change. `StreamResolver` sends them to `extract/SoundCloudBackend.kt` only, which returns an MP3
file or an HLS playlist (AAC or MP3). `playback/TrackSource.kt` resolves such a track before choosing ExoPlayer's file
or HLS source; `download/HlsDownloader.kt` joins the segments and rewrites AAC into a seekable `.m4a`. Go+,
region-blocked and DRM-protected tracks are refused and go through the YouTube matching below.

For the other songs, `SearchRepository.resolveMusicLink` looks each one up on YouTube Music's song search, falling back to the
regular YouTube video search, and `extract/TrackMatcher.kt` picks the upload of the same recording (title, artist,
length within seconds; no unasked-for live/cover/sped-up versions). The matches are ordinary `VideoItem`s, so the
shared-link sheet, library, downloads and player treat them like any YouTube video.

## Navidrome (Subsonic) servers
`extract/Navidrome.kt` lets the listener stream their own music from a Navidrome server (or any Subsonic-API server)
instead of downloading it. `NavidromeRepository` (`core/Contracts.kt`) signs in and browses albums, artists, playlists
and search results; songs come back as ordinary `VideoItem`s with `nd.<song id>` ids (`NavidromeId`), so the player,
queue, library and stats treat them like any other track. `StreamResolver` sends those ids to `NavidromeBackend`,
which returns a signed `/rest/stream` URL (the original file, or 128 kbps MP3 on Data saver). Adding a server song
to the library downloads it from the server like any other track. Plays are scrobbled back to the server.

The connected server has its own tab. `core/ServerMix.kt` sequences up to 25 distinct server songs
from random tracks, starred tracks, frequent albums or the newest albums. Previewing and regenerating
a mix are read-only. Save checks the account again and calls `createPlaylist` with the ordered song IDs.
Disconnecting clears the tab’s saved back stack, including mix previews.

- The password is never stored: requests carry `t = md5(password + salt)` and `s = salt`, per the Subsonic API.
  Servers that refuse tokens (error 41, e.g. LDAP sign-in) get the hex-encoded password (`p=enc:…`) instead.
- The sign-in lives in its own DataStore file (`navidrome.preferences_pb`), excluded from backups
  (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`).
- `usesCleartextTraffic` is on so `http://` servers on a home network or VPN work; everything else Listen talks to is
  HTTPS anyway.
- Server songs have no public link, so share and copy-link actions hide them (`isShareable`).

## Updates & releases
`update/` implements `UpdateManager` against GitHub Releases of a public repo set in Settings (no API key).
APKs are only installed if they are the same package, signed with the same key, and a higher versionCode.
Release signing comes from `keystore.properties` (gitignored). Per-ABI versionCode = base × 10 + ABI index.
Publish with `scripts/release.sh <version> [owner/repo]` (see README).

## Database
Room schema v1 is the shipped baseline (`app/schemas/`). Never use destructive fallback: add a `Migration` in
`data/Migrations.kt` for every version bump; `MigrationsTest` enforces this.
