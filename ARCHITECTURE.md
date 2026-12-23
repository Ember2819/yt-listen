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

## Device sync v1

Sync is an explicit one-time exchange of two complete snapshots. Either device can show the code.
Anyone with the code and network access can participate, including sending deletions. Show it only to
the intended device. There is no discovery, persistent pairing, server account or background listener.

### Pairing and transport

1. The host binds an ephemeral TCP port on its Wi-Fi IPv4 address, picks 32 cryptographically random
   bytes K and shows the ASCII QR payload `listen:1:<IPv4>:<port>:<K>`. Use canonical dotted decimal,
   decimal port 1024–65535 and unpadded URL-safe Base64. Both peers require a distinct unicast address
   on the same Wi-Fi subnet. Never resolve a hostname from the code. Close the listener after one
   accept, after 120 seconds, on leaving the foreground or on dismissal. Start over with a new secret
   on any error. Android uses a 10 s connect timeout, 30 s read timeout and 150 s overall deadline.
2. Both peers send 32 fresh random bytes, then read 32 bytes. The transcript T is the scanner's bytes
   followed by the host's bytes. For each frame derive a separate AES-256 key as
   `HMAC-SHA256(key=K, message=T || UTF8("listen/1/" + label))`. Labels are implicit in the sequence.
3. Each frame is a four-byte unsigned big-endian length N, a fresh 12-byte random nonce, then N bytes
   of AES-GCM ciphertext including the trailing 16-byte authentication tag. No additional authenticated
   data. Check N before allocating. Proofs and receipts have zero plaintext bytes (N = 16). Data frames
   carry up to 8 MiB of uncompressed UTF-8 JSON. Authenticate before parsing.
4. Both send their own proof (`scan-proof`, `host-proof`) and verify the other proof. The scanner sends
   `scan-data`. After validating it, the host replies with `host-data`. The scanner validates, commits
   locally and sends `scan-ok`. The host commits and sends `host-ok`. Close the connection. Each local
   commit merges against a fresh transactional read so intervening playback is retained. There is no
   distributed transaction. If one side committed before disconnection, repeat with a new QR. Changes
   after a snapshot was sent travel on the next sync.

### Snapshot

All six top-level keys are required arrays. Order has no significance except for the explicit positions.
Use integer Unix milliseconds for times, lowercase hyphenated UUID strings and exact case-sensitive keys.
Reject unknown fields, duplicate entity keys, invalid references, unsupported IDs and out-of-range values.
Optional fields use the defaults below and can be omitted.

| Array | Record |
| --- | --- |
| `tracks` | `id` plus optional `title`, `channelName` (empty), `channelId`, `thumbnailUrl`, `lastPlayedAt` (null), `durationSec` (−1), `addedAt`, `lastPositionMs` (0), `favorite` (false). Counts live in counters. |
| `channels` | `id` plus optional `name` (empty), `avatarUrl` (null), `addedAt` (0). |
| `playlists` | `id` (UUID), `name`, `createdAt`, `entries` (array of unique saved track `id` and zero-based integer `position`). |
| `daily` | `id`, `day` (days since 1970-01-01 in the recording device's local calendar), `title`, `channel`. May refer to streamed or removed tracks. |
| `counters` | `id`, `day`, `writer`, `plays`, optional `ms` (0). Day −1 is a saved-track play count with zero milliseconds. Other days require matching daily metadata and vice versa. |
| `marks` | `field`, `id`, optional `member` (empty), `stamp`, keyed by the first three. Retain deletion marks even when the item is gone. |

Use the library backup ID and public-image allowlists. Track IDs are YouTube video IDs, SoundCloud
`sc.artist.track` or Navidrome `nd.song` IDs, at most 200 characters. Only public CDN artwork survives.
Never send local paths, audio, cached images, credentials, signed artwork, search history, download
preferences or settings. New channels have auto-download off. New tracks start as streaming. Existing
downloads stay in place unless their track is removed. Android caps text at 1,000 UTF-16 units, URLs at
2,000, tracks, entries, counters and marks each at 100,000, playlists at 5,000, channels at 10,000 and
daily rows at 60,000. See `SyncFormat` for numeric limits.

### Merge rules

- Each installation has a random writer UUID excluded from device backups. Increment only its own
  component in the same transaction as each play or time update. Take component-wise maxima of plays
  and milliseconds per (id, day, writer), then sum across writers. The empty writer is the shared
  historical baseline, recovered by subtracting known components from local totals. Pre-upgrade copies
  overlap by default. Independent history in the same legacy bucket cannot be distinguished from copies
  and may be undercounted. New file backups optionally preserve `playSources` and playlist `syncId` so
  restoring a copy keeps provenance. File imports still take maximum counts and only add library items.
- Each edit stamp is 13 decimal digits followed directly by a random UUID. Use the greater of current UTC
  milliseconds and the largest observed timestamp plus one. Take the lexicographic maximum per mark,
  with missing values older than any stamp. Reject timestamps more than 24 hours ahead. Clock skew can
  affect independent edits made before the next exchange.
- Keep a track, channel or playlist copy only if its `SAVE`, `CHANNEL` or `LIST` stamp is newer than any
  `DELETE`, `UNSAVE_CHANNEL` or `DELETE_LIST` respectively. Without a deletion either copy survives.
  Ignore older copies even after a re-add, including their saved-track counters. Daily history survives
  track removal. `CLEAR` with empty id starts a new daily history. Only daily records and counters from
  the highest clear generation survive, even if an offline device kept listening in the old generation.
- Merge `FAVORITE`, `TITLE`, `POSITION` independently by newest stamp, including false and position zero.
  On equal stamps use logical OR, greater title and greatest (lastPlayedAt, lastPositionMs) respectively.
  Always take the latest lastPlayedAt. Preserve device-local media state.
- Assign new playlists random UUIDs. For legacy lists use the UUID obtained from the MD5 digest of UTF-8
  `listen:<createdAt>:<ordinal>` with UUID version 3 and RFC variant bits, no namespace prefix. Ordinal
  starts at zero among lists with that creation time in original insertion order. Renaming retains the
  ID. Latest `NAME` wins, then greater name. For membership and order the mark id is the playlist UUID
  and member is the track ID. Keep entries whose `ADD` beats any `REMOVE` and track deletion. Choose the
  position with latest `ORDER`, then greater position. Sort by position then track ID. Gaps are allowed.
