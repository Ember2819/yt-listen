# Listen for desktop and local device sync

## Scope and baseline

Build from Android 1.11.0 (395ba46) on branch `feat/desktop-and-lan-sync`. The product is the same Listen library, player, search and settings in a desktop window. Linux x86-64 is the primary delivery and verification target following the scope update. The macOS and Windows build definitions remain available for manual testing. The source of truth for the design is the Android implementation in this checkout, including the fonts and all of the theme variants. The phone target is this repository's Android app. The local iOS build cache is unrelated to this branch.

Adapt [PR 14](https://github.com/Ember2819/yt-listen/pull/14) at 7160cc5. Its database predates the account-scoped Navidrome changes. Preserve released schemas 1–3, migrate existing installations without destructive fallback, and test the upgrade with populated data. The PR is a source for the feature only. Leave its branch and review state untouched.

## Product requirements and acceptance

1. **First launch and repeat launch.** Open directly into Home. Restore the last theme, library and paused queue without a network dependency. No sample items, onboarding or second library format. Start slow work on demand or in the background. Use a platform data directory with a test override. A second launch must not race the database or playback state. Measure time to first useful content, including in the packaged app.
2. **Presentation.** Reuse the actual Slate components, navigation, dock, Home shelves, toasts, gestures, menus, sheets, player, icons and Geist typography. Retain the 15 palettes, four appearance modes, dither, motion, wallpapers, blurred cover and live spectrum. A compact window should look like the phone. Accommodate wide and short windows, display scaling, scrolling, mouse, keyboard and focus without cutting off actions. Provide keyboard navigation, media shortcuts and a way to control background playback.
3. **Discovery.** Use the same search, suggestions, recent searches, channel paging, following and periodic refresh. Support pasted links and launching with a link. Preserve playlist previews, imports, SoundCloud streaming, Spotify and Pandora matching, fallback order, quality and link sharing. Keep the Navidrome tab, search, browse, mixes, playlist writes, lyrics, scrobbling and account isolation.
4. **Library.** Retain all Library tabs, filtering, sorting, rename, play history, favourites, channel settings, playlist order and pins, individual and bulk queue/download actions, queue-to-playlist saves, reconciliation, retry and cancellation. Use the same Room entities and transactions, settings keys, playlist logic, backup format and listening statistics. Work offline from local files. Backup restores stay additive and require explicit confirmation. Never send credentials, signed artwork URLs or device paths in exports.
5. **Player.** Provide real decoded audio from files and streams, seeking, chapters, timed/plain lyrics, accurate playing state, queue occurrence identity, play-next, reorder, clear, reversible shuffle, repeat, speed, silence skipping, normalization, sleep timers, failure recovery, offline priority, scrobbling, resume and daily listening time. Stop stale media on account changes. Decode only during playback. Close children, persist the last bookmark and release resources on exit.
6. **Sync.** Settings → Device sync on both builds. Show a one-use code on desktop, scan on Android and exchange in both directions in that same session. Also support the reverse role with a QR image on desktop. Keep phone-to-phone sync. Handle Ethernet and Wi-Fi on the same IPv4 subnet. Explain the deletion effect and one-off nature of the transfer. Restrict the listener to the selected address and the visible session. Close on dismissal, timeout or backgrounding. Never log the code. Reject invalid input before writing. Support retry with a new secret.
7. **Sync data.** Reuse the PR's authenticated transport, bounded snapshots, counters by writer, playlist identities, per-field stamps, deletion marks and reset generation. Handle scoped Navidrome songs and older aliases consistently. Sync saved songs, favourites, titles, ordered playlists, channels, positions, plays and listening time. Keep new tracks streaming, new subscriptions manual and existing local downloads in place unless a deletion wins. Exclude audio, pictures, credentials, settings, pins, current queue and search history. Validate and merge on fresh transactional state. Repeated, reversed, interrupted and three-device transfers must converge without double counting.
8. **System integration.** Translate Android-only facilities to the host. Use native file dialogs, desktop clipboard, window and notification controls, and desktop releases. Retain Android Auto, launcher widgets, phone haptics, Android permissions and APK installation on Android. Do not show unsupported phone controls as functional desktop actions. Guard updates against wrong-platform downloads and unexpected execution.
9. **Distribution.** Support the Gradle wrapper, desktop-only builds without an Android SDK, and native package builds per host with a bundled JVM. Enumerate runtime prerequisites and licenses, provide repeatable platform build jobs and local launch instructions. No remote publishing is part of this change.

## Architecture and contracts

Kotlin/JVM 17 with Compose Multiplatform for desktop, Kotlin 2.2.21, Room 2.8.3 with bundled SQLite, DataStore, OkHttp, Kotlin serialization, Coil 3, ZXing and FFmpeg. Compile portable Android Kotlin sources directly into the desktop module so changes to product behavior apply to both. Keep host dependencies in small platform files. Avoid generated source rewriting, fake platform packages and copied screen implementations. Android continues to use Media3, WorkManager, framework SQLite and its own platform hooks.

- Shared files stay in `app/src/main/java/dev/ytlisten`. Put Android-specific extractions in files prefixed `Android`. Desktop-only files go under `desktop/src/main/kotlin/dev/ytlisten` with the matching package, prefixed `Desktop` where replacing excluded sources. Tests live in the respective test trees. The integration owner manages Gradle, source selection and dependency versions.
- The integration owner supplies `dev.ytlisten.platform.PlatformContext` (Android Context or desktop java.io.File data root), `LocalPlatformContext.current`, `AppLog` matching Log.d/w/e/i, `elapsedRealtime(): Long` (milliseconds) and desktop `executable(name: String): String` for ffmpeg and yt-dlp. Desktop resources use `/font/geist.ttf`, `/font/geist_mono.ttf`, `/raw/font_license_ofl.txt` and the app icon. The desktop integration owner supplies `dev.ytlisten.BuildConfig` with VERSION_NAME and DEFAULT_UPDATE_REPO.
- The desktop `dev.ytlisten.data.Engine(val app: File)` mirrors Android's member names, including scope, db, settings, playbackState, storage, navidromeStore, resolver, chapters, ytDlp, search, library, player, downloads and updates. AppDatabase, Storage, PlaybackStateStore and RoomLibraryRepository remain shared. Use `dev.ytlisten.data.withTransaction` as the platform Room transaction extension. Android wraps Room's standard transaction, desktop uses a writer connection and immediate transaction. Use suspend DAO methods on both.
- The integration owner provides shared `LibraryRepository.syncDevices(scanned: String?, hostAddress: String?, showCode: (String?) -> Unit): String?`, the adapted `pairDevices(engine, scanned, hostAddress, showCode)`, platform network binding and `DeviceSyncSheet(onDismiss: () -> Unit)` with `LocalSyncDemo`. Sync storage supplies `SyncStorage(engine).snapshot()` and `.receive(state)`. Each installation uses a local UUID from `dev.ytlisten.data.syncWriterId(engine: Engine): String` supplied by integration.
- Desktop `DesktopPlayer(engine: Engine) : PlayerController` exposes `suspend fun shutdown()`. Use FFmpeg and JVM PCM output. Desktop `DownloadScheduler(engine: Engine)` exposes Android-equivalent scheduling methods and `suspend fun shutdown()`. Desktop `DesktopUpdateManager(settings: SettingsRepository, scope: CoroutineScope) : UpdateManager` handles automatic and manual checks.
- The extractor constructors remain source-compatible for Android and accept PlatformContext on desktop. Desktop `YtDlpBackend(app: File)` supplies the existing resolve and download contracts. Settings can call `Wallpaper.load(context)` and `Wallpaper.replace(context, uri)` where desktop context and URI are File, removal passes null. Return Compose ImageBitmap on the desktop for wallpaper previews.

## Tickets and ownership

| Ticket | Owner | Delivery and verification |
| --- | --- | --- |
| D01 | Integration | Set up Gradle, shared sources, platform contracts, singleton lifecycle, private paths, shared settings/queue storage, Room and lazy engine. Build and run both targets. |
| D02 | Codex 6.2 Sol high | Port PR 14 data, protocol and merge rules onto current Room with a v4 migration. Own Database, Migrations, RoomLibraryRepository, LibraryBackup, SyncDao/State/Format/Storage/Protocol, schemas and their tests. Verify legacy identities, edits, deletes, resets, counters, size limits, backup and transport. |
| D03 | Codex 6.2 Sol high | Desktop playback and persistence in the playback package. Implement the full PlayerController, real PCM/spectrum, transitions, server invalidation, stats and tests. Exercise the decoder on generated non-musical fixtures and a test sink. |
| D04 | Codex 6.2 Sol high | Desktop download scheduler, progressive and HLS handling, atomic completion and artwork in the download package. Reuse portable download algorithms. Cover recovery, cancellation and local HTTP fixtures. |
| D05 | Codex 6.2 Sol high | Portable extractor chain, backend persistence, Navidrome store and sessions, desktop yt-dlp adapter in the extract package. Test local fixtures, timeout and cancellation. |
| D06 | Opus 5.6 high | Theme, dither, shape, Artwork and PlayerBackdrop portability. Preserve the phone rendering and share drawing logic. Provide desktop font, image, wallpaper, palette and motion adapters and tests. |
| D07 | Opus 5.6 medium | Share Settings and backup/updates UX, integrate the Device sync entry from PR 14, desktop file dialogs and release checks. Own ui/settings except DeviceSyncSheet, and desktop update code. Verify backup failure handling and platform selection. |
| D08 | Integration | Port the PR's Android QR/camera UI, implement desktop QR display/import, host selection, one-shot networking, cancellation, writer identity and device-independent integration tests. |
| D09 | Integration | Share remaining screens, root, navigation, view models and components. Adapt back handling, clipboard, shortcuts, native controls, links, date and disk observations. Test navigation at multiple window sizes. |
| D10 | Integration | Package, document and profile. Verify Android unit suite, lint, debug and shrunk builds, desktop suite, temporary-library end-to-end flows, native launch, QR exchange, restart, offline output and UI renders. Record measured results and hardware limitations. |
| D11 | Opus 5.6 high | Review the integrated PR 14 port for data loss, interrupted commits, repeat/relay correctness, migration, account boundaries and foreground LAN lifetime. Report actionable cases to the integration owner. |
| D12 | Opus 5.6 medium | Review the desktop player, decoder, network bridge and queue persistence against the existing mobile contracts. Check stale callbacks, failures, leaks and cancellation on account changes or shutdown. |
| D13 | Codex 6.2 Sol high | Integrate Linux MPRIS with the session bus for system controls and now playing metadata using the real player. Start after first UI content, handle a missing bus, protect signed artwork and verify in a private bus session. |
| D14 | Integration | Address review findings. In particular, prevent linked legacy song duplicates, stop sync on hide, distinguish incomplete streams from end of playback, and test all three paths. Prioritize the requested Linux release and desktop experience. |
| D15 | Opus 5.6 high | Recheck linked-song convergence, journal ordering, clock repair, foreground cancellation and file backups after the D11 fixes. Review the new matching and integration tests for regressions. |
| D16 | Integration | Verify the packaged Linux app with Android in a private virtual subnet using real QR codes, a populated Android v3 database and independent desktop data. Confirm startup, visual layout and file integrity in both apps. |
| D17 | Codex 6.2 Sol high | Linux tray for desktops that provide a StatusNotifierWatcher without an AWT tray. Verify activation, safe recovery when the tray service goes away, player controls and process cleanup on a private bus. |
| D18 | Integration | Profile the Linux launcher, defer unused network clients, measure class sharing on the bundled runtime and check that each shortcut changes the rendered screen. Record startup and idle resource measurements. |
| D19 | Integration | Exercise the installed layout from both Linux distribution formats, including offline playback on the real audio path, media controls, library restart and the menu launcher. |
| D20 | Opus 5.6 high | Inspect the shared interface and platform effects for missing desktop paths, mouse and keyboard problems, and accidental changes to existing phone interactions. Check the shortcut routing against the packaged smoke findings. |
| D21 | Codex 6.2 Sol high | Inspect the desktop download and provider integrations against Android’s user-visible behaviour, filesystem integrity and account changes. Trace recovery, cancellation and failure cases with the shared repository. |
| D22 | Codex 6.2 Sol high | Re-evaluate metered connection eligibility during Linux downloads. Suspend and resume the same claim without spending a retry. Verify with deterministic tests of active and waiting jobs. |
| D23 | Opus 5.6 medium | Harden the desktop yt-dlp process lifetime on timeout, cancellation and early parent exit. Ensure process cleanup is private to the spawned job and test a child inheriting stdout. |
| D24 | Integration | Check structured provider errors and partial download identity, fix replacement of a missing download and ensure account changes can interrupt waiting for response bodies. Cover local HTTP regressions on both platforms. |
| D25 | Integration | Package Debian from the verified Linux app image, preserve executable permissions and match the menu application identifier to the window and media integration. |
| D26 | Opus 5.6 medium | Review the final Linux package and startup path, including the native launcher, private training, class archive, desktop files, tool selection and dependencies. Check realistic Linux portability and upgrade or data risks. |
| D27 | Integration | Verify the extracted packages with paced PCM output, paused bookmarks, keyboard focus, user-menu registration in a temporary profile, and both roles of the QR exchange. Keep Linux as the default CI target and offer other hosts on demand. |
| D28 | Integration | Resolve the Linux review findings. Open dialogs in a user folder, recover quick relaunches during shutdown, handle multiple webcam device nodes, verify window grouping, and add installation coverage on the Linux CI host. |
| D29 | Integration | Check the packaged Linux UI against a local Subsonic-compatible test server. Use a private profile for sign-in, server search, playback, download and offline access. Verify the Linux artifacts and keep Android pairing tests isolated from a regular phone installation. |
| D30 | Integration | Correct the X11 window dimensions after the window manager reports its frame insets. Verify compact and wide restores, keyboard and mouse instructions, and native backup dialogs. |
| D31 | Integration | Profile a library with 10,000 generated tracks and 100 playlists. Verify search, startup and idle behaviour under a constrained CPU quota with no access to any real user data. |
| D32 | Integration | Check a separate development-signed, optimized Android test package against the finished portable Linux build. Keep the emulator on an isolated network and use only generated test data. |
| D33 | Integration | Share overlapping desktop library queries while screens are collecting them. Verify updates, independent sort orders and release of unused snapshots. Measure the result on the same 10,000-track fixture. |
| D34 | Integration | Pair two packaged Linux instances using independent libraries with 5,000 generated tracks each. Exchange a further edit with roles reversed. Check playlist positions, favourites, listening totals, resume positions and database integrity on both sides. |

## Execution gates

1. Confirm baseline, write this spec, then assign the independent tickets in parallel. Keep edits in one new branch and preserve unrelated workspace files.
2. Resolve desktop dependencies and compile the host boundaries. Use the current Android tests to catch regressions throughout. Serialize high-memory builds on this host.
3. Integrate real repositories and shared screens. Exercise failures with temporary data and local test servers. Compare the running UI with the phone layout. Review access to secrets, deletion paths, cancellation, duplicate launches and shutdown.
4. Assemble runnable artifacts, run tests and measure startup again after packaging. Document remaining OS and physical hardware checks explicitly. A configured build job alone is not evidence of a platform test.

## Linux verification record

The desktop build uses 156 Kotlin files directly from the phone source set, including 91 UI files. The shared files include Home, Search, Library, settings, playlists, browsing, player UI and statistics. Android keeps its activity, platform services, media session and widgets. The Linux host supplies the window, audio output, file dialogs, system controls and installer.

### Pairing with Android

I used the packaged Linux app and an Android 16 emulator on a private subnet. The Android profile started with a populated version 3 database. Opening Listen migrated it to version 4. The desktop and phone had distinct saved tracks, favourites, playlists and listening totals. The tests used synthetic data and disposable profiles.

- The phone read the computer's code through the Android image picker and through a virtual camera running the Android scanner.
- With the roles reversed, the computer read the phone's code through the desktop image picker. Both apps reported a successful sync.
- After all three exchanges, each database had six tracks, two favourites, two ordered playlists, 27 plays and 6,000 ms of listening time. Repeated sync preserved the totals. Both databases passed SQLite integrity and foreign key checks.

I also paired the final portable Linux executable with a fresh, optimized Android 11 x86-64 test installation. With the whole code in the virtual camera frame, both devices reported success. The phone showed all three tracks from Linux, one favourite, a nine-minute playlist and no local audio. I marked another track as a favourite and removed one from the phone library. After a second camera scan, Linux showed the two remaining favourites and retained their playlist order. The three listening entries still totalled 15 plays and 3,000 ms. SQLite integrity and foreign key checks passed after shutdown.

The [desktop guide](DESKTOP.md#verify-the-linux-build) explains how to repeat the package and local network tests. On a physical phone, check permission denial, the camera in both orientations, switching apps during pairing and the phone's return to the library. Use a disposable library for removal and reset tests.

### Android regression checks

The debug unit-test report contained 653 cases across 84 suites. 645 passed and eight live-provider cases were skipped. The Android lint task passed with no errors. All 23 warning messages also appeared in the earlier report. The optimized test build uses the same shrinker settings as release with a separate application ID and a development signing key.

### A local server and offline playback

The Linux package connected to a loopback Subsonic test server with a temporary account and generated silence. Server search found a song, artist and album. Play started a ranged stream. Saving through the right-click menu produced a byte-for-byte copy of the test WAV. The download played after the server shut down and after disconnecting the account. The virtual ALSA output received PCM samples. The test used a private session bus for MPRIS controls.

In the running app, double-clicking the right side of the artwork moved the position from 6.7 to 16.7 seconds. The native dialog wrote a `.listen` backup to a temporary home folder. Importing it required confirmation and preserved the single existing track and the audio file. Restart restored the dark Cobalt palette and a paused player at exactly 16.7 seconds.

### Linux packages

The app image, Debian package and portable archive came from the same build. Linux ran 100 tests in 27 suites on a private session bus with the bundled decoder. All passed, including tests for the player, downloads, scanner, sync, tray, MPRIS and shared library queries. The private network test paired two packaged instances, passed a video of the QR screen to the other scanner and swapped roles. Each database ended with three matching tracks, playlists, favourites and listening entries.

- The Debian check extracted the package into a sandbox. It launched as a regular user through `/usr/bin/listen` with a read-only `/opt/listen`. Playback, volume, native file export and keyboard focus worked. Both 1050×680 and 360×490 windows restored at their previous sizes.
- The portable test extracted into a path with spaces, verified the files against the original image and tested menu registration and removal. The menu tool refused to overwrite an unrelated entry. The portable package passed the same playback and restart tests.
- A separate test ran through a symlink using the default renderer selection, a temporary XDG data directory with spaces and no session bus. All three starts kept the 446×770 window size. The final run disabled JVM class sharing to exercise the fallback.

### Startup measurement

I measured Linux x86-64 with software rendering on a private X display. Each run started a new process with local files already on disk. The JVM shared class archive was trained on a separate empty profile. The desktop trace starts on entry to `main` and ends on the first Compose content frame. It excludes JVM startup, window-manager delay and subsequent library or network work.

With a CPU quota of 90% of one logical core, three launches with the configured archive reached that frame in 1,128 ms, 1,147 ms and 1,243 ms. Resident memory at the measurement point was 181–182 MiB. These are local measurements. Hardware, filesystem caching and display drivers affect launch time.

For the final portable package, the CPU quota was 65% of one logical core. A fresh start took 1,818 ms to the first Compose frame and 2,356 ms from launching the executable to detecting a visible window with content. A populated profile took 1,847 ms and 2,112 ms respectively. The measurement from the shell includes polling overhead. A separate launch through a symlink took 1,807 ms to the first frame with class sharing enabled and 3,940 ms with it disabled. With a downloaded server track paused and Settings at rest, the process used about 0.12% of a core over eight seconds and 200 MiB of resident memory.

### Large library

The same 65% quota applied to an isolated Linux profile containing 10,000 generated tracks, 100 playlists and 10,000 playlist entries. The first Compose content frame took 1,789 ms. A snapshot 2,686 ms after launching the executable showed the populated Home shelves. Filtering Library for a unique title returned the expected single result. SQLite integrity and foreign key checks passed.

I captured Library 950 ms after switching tabs in both builds. The earlier build was still showing placeholders with a zero count. With shared query results the count read 10,000, the filter and playback controls were available and the first row was appearing. The regression test also checks that an edit reaches every subscriber and that the last subscriber leaving releases the cached rows.

A second test used two packaged Linux instances on isolated network interfaces. Each started with 5,001 different tracks, 51 ordered playlists and an entry in the listening history for each track. After displaying and scanning a code they had 10,002 tracks each. Adding one more track with its playlist and history, then exchanging roles for a second scan, left each instance with 10,003 tracks, 103 playlists, 437 favourites and 395,006 plays. The repeatable test compares the playlist name and position, favourite, play count, resume position and listening history for each of the 10,000 generated entries. Both databases passed SQLite integrity and foreign key checks after each exchange.
