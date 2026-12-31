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
`player` is a facade over a Media3 `MediaController` connected to `PlaybackService` (MediaLibraryService), so
playback survives screen-off and shows the native media notification / lockscreen / quick-settings player.

### Queue and listening history

The service assigns an occurrence number to each queue entry, including repeated tracks. The controller sends the
displayed queue revision, current index and a digest of the occurrence numbers with remove, drag and clear requests.
The service verifies these before editing. A playlist addition uses a single Media3 batch.

`ShufflingPlayer` reorders the ranges on either side of the current source to keep its position and buffer.
The saved order uses indices into the saved queue because occurrence numbers are local to the process. Startup and
Media3 resumption share one restore. Unsaved streams retain a title, artist and duration in the local playback store.
The resolver obtains a new stream URL on demand. A saved track removed from the library drops out on restore.
The playback store records the last occurrence issued at removal. Both delayed saves and new playlists skip retired
occurrences, while an explicit addition of the same song gets a fresh number. Restore retries if a row disappears
during the database lookup.

The controller observes metadata for the IDs in the queue. Above 999 distinct IDs, one Room invalidation listener
refreshes bounded queries in a single transaction so every batch reflects the same snapshot. Saving a queue as a
playlist waits for confirmed occurrences, preserves the first eligible copy of each song and keeps existing rows.

`PlaybackBookmarks` orders long-track position writes and reads. A newer seek cancels a pending resume.
The process-wide `PlaybackSaveSequence` lets the last queue save finish after the service stops. The next
service waits for that save before restoring. A pending bookmark is resolved in the same write order.
Listening time uses the elapsed clock and splits at local midnight. Stats resets run in sequence with writes,
so a delayed flush can only count the portion of playback after the reset.

### Offline downloads

Playlist downloads recheck membership and local files, then mark the confirmed missing songs as queued in one
Room transaction. Startup can recover the whole batch if the app stops before WorkManager accepts every job.
Submissions follow playlist order. Cancelling or removing a track invalidates its pending submission.
Workers for an ID run one at a time. A worker commits completion only if the row is still
downloading and the file move succeeds. Progressive transfers check response ranges and compare any saved prefix
when a server ignores a range request. HLS and progressive transfers keep incompatible partials separate.
HTTP 416 counts as EOF only if the server reports the exact number of bytes already received and any known total
agrees. Startup and the Downloads tab check that completed files are present, nonempty and match any recorded size.

HLS downloads expect a complete playlist and whole segments. Segment requests start in parallel.
Each response streams into the same file in playlist order. A response that arrives out of order can be
closed and fetched again in turn so it cannot block an earlier request on the server. An interruption or partial
response rolls back only the unfinished segment. Local storage errors stop the transfer without network retries.
MP3 segments form the finished file directly. AAC needs additional space while the joined fragments are remuxed
into a seekable MP4.

Each download worker keeps its notification ID across progress updates. The Cancel broadcast includes the track
ID in the intent data because Android ignores extras when matching pending intents.

Artwork downloads stream to temporary files. The decoder checks the image bounds and samples large covers before
publishing the wide and square versions. A server account change cancels pending audio and artwork reads.
Use `Storage.squareThumbFile` to write a square and `Storage.cachedArtworkFile` to read offline artwork.
SoundCloud and Navidrome IDs can end in `_sq`, so a square uses `.sq.jpg` when the old `_sq.jpg` suffix could
name another track's cover. Playback and widgets can use the original wide cover after an upgrade.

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

### YouTube livestreams

A channel's Live tab is a list of its own (`SearchRepository.channelLivestreams`), because YouTube leaves streams out of
its videos. Streams that haven't started are dropped: NewPipe and Piped list them as videos without a length, dated in
the future.

A live stream resolves to an HLS playlist (`ResolvedStream.isLive`), audio only where YouTube offers it, for ten minutes
at a time, since it can end and become a recording at any moment. It reaches back up to an hour. `PlayerState.durationMs`
is that window, and its end is now. Being up to `LIVE_EDGE_MS` behind counts as live.

`playback/LivePlayback.kt` keeps the listener's place when a stream has to be loaded again, because positions in it are
only good while it stays loaded. It unloads a stream that has been paused for ten minutes. Livestreams have no bookmarks,
and a restored queue starts them live. The library doesn't take them: `Track.isLiveStream` tells one in the queue.

A stream that has just ended can still be in pieces. It plays from HLS, but is only saved once the playlist covers its
whole length (`ResolvedStream.mayBePartial`).

## X (Twitter) accounts
`extract/X.kt` reads X the way its site does for someone who isn't signed in: `XClient` asks for a guest token and calls
the site's own GraphQL queries. There is no login, and private or sign-in-only posts are reported as such. The query ids
are constants in `XClient`; X answers 404 once it retires one, and the app then says to check for an update. The site's
Videos and Live tabs need an account, so a channel page is the account's timeline with everything but its own videos and
livestreams filtered out.

Ids (`XId`) are `x.v.<post>.<n>` for a posted video, `x.b.<broadcast>` for a livestream or its replay, and
`x-<username>` for an account where a YouTube channel id goes, so saved channels, auto-add and backups need no database
change. `ChainSearchRepository` and `StreamResolver` send these to `XClient` and `extract/XBackend.kt` only.

Posted videos have audio-only HLS playlists. Livestream replays only come as MPEG-TS with the picture, so the smallest
one is used: the player disables the video track, and `download/TransportStreamAudio.kt` drops the picture as segments
arrive. The data is still transferred. X Spaces aren't supported.

## Navidrome (Subsonic) servers
`extract/Navidrome.kt` lets the listener stream or download their own music from a Navidrome or Subsonic server.
`NavidromeRepository` (`core/Contracts.kt`) signs in and browses albums, artists, playlists and search results.
Songs are ordinary `VideoItem`s with IDs of the form `nd.<account>~<song id>`. The account key is derived from the
normalised server URL and username, so changing the password preserves the library. Migration 2 to 3 reads
the account from each older song’s cover URL, stores just the account key in `legacyServerOrigin` and clears
the URL. The original `nd.<song id>` stays in place for downloads, history, playlists and saved queues.
Tracks without a known account remain available offline. Streaming them requires linking the original
account from the song menu.

Exports put each known account key in the song ID and matching playlist entries. For older backups, the
importer checks the raw ID, add time, title and available metadata before reusing a local song. Artist names
are compared at the backup's text limit. A song linked to an account can match a backup that fills in its
placeholder title when the artist and duration agree. Both linked and unlinked songs can carry an optional
`legacyMatchKey` derived from the original song ID, add time and title. It supports reimport after a rename
without exporting the old title. Conflicting song metadata still prevents a match, and server access still
requires the matching account. Unmatched older songs remain unlinked unless the listener explicitly
selects the displayed account. If the original ID conflicts with an existing row and no account was selected,
the import stops before making changes.

`StreamResolver` sends those IDs to `NavidromeBackend`, which returns a signed `/rest/stream` URL (the original
file, or 128 kbps MP3 on Data saver). `ServerSessions` serializes sign-in changes with the final download
commit. A change invalidates remote resolutions, cancels server transfers and waits for Media3 to discard
stale buffers before publishing the new credentials. Local audio can keep playing.
Signed cover URLs stay out of the track database, system media metadata and backups. Downloaded songs and local
artwork remain available offline. Scrobbles and server lyrics require the matching account.

The connected server has its own tab. `core/ServerMix.kt` sequences up to 25 distinct server songs
from random tracks, starred tracks, frequent albums or the newest albums. Previewing and regenerating
a mix are read-only. Save checks the account again and calls `createPlaylist` with the ordered song IDs.
Disconnecting clears the tab’s saved back stack, including mix previews.

- The usual sign-in stores a token and salt for Subsonic requests. Servers that refuse tokens (error 41, e.g.
  LDAP sign-in) require a reversible hex-encoded password (`p=enc:…`) in the same private sign-in store.
- The sign-in lives in its own DataStore file (`navidrome.preferences_pb`), excluded from backups
  (`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`).
- `usesCleartextTraffic` is on so `http://` servers on a home network or VPN work; everything else Listen talks to is
  HTTPS anyway.
- Server songs have no public link, so share and copy-link actions hide them (`isShareable`).

## Updates & releases
`update/` implements `UpdateManager` against GitHub Releases of a public repo set in Settings. It chooses
an Android release with a compatible ABI and keys cached APKs by asset URL, ID and digest. It checks size
and SHA-256 when provided, then requires the same package and signing key and a higher version code.
The installer receiver accepts callbacks for the active session. `ListenActivity` launches a pending
confirmation while resumed. A standard installer prompt can survive process loss. The session store checks
ownership before restoring the request and clears it after a successful launch. Dismissal abandons the session.
Turning off automatic checks removes the update notification while allowing a manual install to finish.
Release signing comes from `keystore.properties` (gitignored). Per-ABI versionCode = base × 10 + ABI index.
See [Releasing](docs/RELEASING.md) for the tag workflow and local builds.

## Database
Schemas 1 and 2 in `app/schemas/` shipped in previous releases. Schema 3 adds nullable server account
and backup matching keys. Add a migration in `data/Migrations.kt` for every version bump.
`MigrationsTest` checks migration coverage and the identities of the shipped schemas.
