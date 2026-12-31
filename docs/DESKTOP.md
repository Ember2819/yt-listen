# Listen on Linux

Listen opens directly into the same Home, Search, Library and Settings screens as the Android app. A connected Navidrome account adds the Server tab. Resize the window to use the phone layout or give a long playlist more room. Each computer has its own library. Use [Device sync](#device-sync) for a two-way merge with another computer or an Android phone.

## Run the Linux build

Extract the `listen-<version>-linux-x64.tar.gz` archive into a permanent location. Open `Listen/bin/Listen` from a file manager or terminal. Keep the whole `Listen` directory together. Run `Listen/menu.sh` once if you want to add the extracted app to your application menu. Run `Listen/menu.sh --remove` to remove just the menu entry. The Linux build job also produces a Debian package. Install it with the system package manager and launch **Listen** from the applications menu or run `listen`. Both packages include a Java runtime, FFmpeg and yt-dlp. They use the same data directory, so you can replace the app without moving the library.

Linux needs a graphical session with X11 or XWayland, a working audio output through ALSA, and system fonts. The desktop’s media controls use [MPRIS](https://specifications.freedesktop.org/mpris/latest/). If your desktop has no tray, minimize the window to keep playing. On desktops with a tray, closing the window during playback or a download keeps Listen running in the tray. **Ctrl+Q** always quits. The next launch restores the queue paused.

The default data directory is `$XDG_DATA_HOME/listen` or `~/.local/share/listen`. It contains the database, downloads, preferences and sign-in state. Keep it private. To try an empty profile without touching your library, run `LISTEN_DATA_DIR="$(mktemp -d)" Listen/bin/Listen`. Only one instance can use each directory. Launching again brings the existing window forward. Passing a supported public link as an argument opens it in Listen.

### Keyboard and mouse

| Action | Shortcut |
| --- | --- |
| Home, Search, Library, Settings | Ctrl+1, Ctrl+2, Ctrl+3, Ctrl+4 |
| Search | Ctrl+F |
| Server or sign in | Ctrl+5 |
| Settings | Ctrl+, |
| Device sync | Ctrl+D |
| Now playing | Ctrl+P |
| Play or pause | Space |
| Previous or next | Ctrl+Left, Ctrl+Right |
| Seek by 10 seconds | Ctrl+Shift+Left, Ctrl+Shift+Right |
| Adjust a focused slider | Arrow keys or Home and End |
| Move a focused queue item | Alt+Up, Alt+Down |
| Remove a nonplaying queue item | Delete |
| Volume down or up | Ctrl+−, Ctrl++ |
| Mute or restore volume | Ctrl+M |
| Back or close a sheet | Esc |
| Keyboard shortcuts | F1 |
| Quit | Ctrl+Q |

Right-click a track or queue entry to open its actions. In Now playing, double-click either side of the artwork to seek by 10 seconds, or drag it sideways to change tracks. Space works normally while typing. The speaker button in the player opens the volume control. System media keys work through a player-aware desktop or an MPRIS client such as `playerctl`.

### Platform differences

- Downloads, update checks and periodic channel refresh run while Listen is open. Interrupted downloads restart on the next launch and reuse partial files when a strong server version tag confirms the audio is unchanged. The unmetered-network preference is available when NetworkManager can report the connection cost.
- The desktop update screen filters GitHub releases by operating system and architecture and opens the release page. You control installation. Android keeps its separate signed APK update flow.
- File dialogs, clipboard sharing, the tray and system media controls use the computer’s facilities. Android Auto, launcher widgets and icons, vibration and phone notification permissions remain Android features.
- Linux x86-64 is the primary desktop target. The Desktop workflow builds and tests Linux on pull requests. Select **Also build the macOS and Windows installers** on a manual run to include the other hosts.

## Device sync

1. Open **Settings → Device sync** on both devices. Use the same local IPv4 network. A computer on Ethernet can pair with a phone on Wi-Fi.
2. Choose **Show QR code** on either device. If several networks appear, select the one shared by both. The code expires after two minutes and works for a single connection.
3. On the second device, choose **Scan QR code** or **Open QR image**. Keep all four corners of the code visible in the camera frame. For a computer without a camera, the simplest route is to display the code on the computer and scan it with the phone.
4. Keep Listen visible until **Sync complete** appears on both. A different window can have focus on Linux. Minimizing, hiding the app, locking the phone or dismissing the sheet stops the exchange. Repeat these steps to sync again.

**Only share the code with the intended device.** The code is the credential for that session. Any device that can see it and reach the listener can exchange library changes, including deletions. Delete any saved QR image after use. There is no cloud account, permanent pairing or background listener.

| Exchanged in both directions | Stays on each device |
| --- | --- |
| Saved tracks, names, favourites, plays and resume positions | Audio files, cached artwork and download state |
| Playlists, order and saved channels | Playlist pins and automatic download choices |
| Listening history, daily totals and stats resets | Queue, searches, settings and account credentials |

A newly received track starts in streaming mode and a newly received channel has automatic downloads off. Existing downloads stay available unless a track removal wins. **Removing a track on one device can remove the other device’s download. Clearing stats also syncs.** Back up your library in Settings before pairing if you want to keep a copy of your saved tracks and playlists. Importing a file backup adds to your library. The backup excludes audio and daily stats.

For plays recorded before Device sync was available, Listen cannot tell whether two copies came from the same device. When these older counts overlap for the same song, it keeps the larger value to avoid double counting. Subsequent plays on each device are counted separately.

To stream private server songs, sign in separately on both devices with the same server address and username. Listen carries a link for the matching original copy of a legacy song, so linking it on one device preserves its history and playlists on the others.

### Troubleshooting

- A connection failure usually means the code expired, the devices are on different subnets, client isolation is enabled or a firewall blocks incoming connections to Listen. Allow Listen on the private network or reverse which device shows the code. Never open a router port to the internet.
- After an interruption, show a new code and retry. One device may already have committed its changes. Repeating the transfer is safe. Changes made after the first snapshot can travel on the next sync.
- If the camera is unavailable, close other camera apps or use the QR image picker. Linux tries the available `/dev/video*` nodes in numeric order and skips devices that cannot deliver frames. To choose a specific camera, launch with `LISTEN_CAMERA=/dev/video2` using the device number for your camera.
- Use current builds on both devices. Check both clocks if dates are wrong. If a combined snapshot exceeds 8 MiB, use **Library backup** to transfer saved library items.

## Build from source

Use a full JDK 17. The desktop-only build skips Android SDK setup. A development run uses FFmpeg and yt-dlp from `PATH`. Override either one with the absolute executable path in `LISTEN_FFMPEG` or `LISTEN_YT_DLP`.

```sh
./gradlew -PdesktopOnly :desktop:run
```

For a self-contained package, install Bash, curl, tar, xz, make, a C compiler and NASM on x86-64. The [tool build](../scripts/desktop-tools.sh) checks pinned SHA-256 digests and builds a small audio and camera configuration from [FFmpeg source](https://ffmpeg.org/download.html). It also stages the [yt-dlp release](https://github.com/yt-dlp/yt-dlp#release-files). For the Linux release build, install musl-gcc and Linux API headers (`musl-tools linux-libc-dev` on Debian), then set `LISTEN_STATIC_FFMPEG=1`. This keeps FFmpeg independent of the build machine’s glibc. Set `LISTEN_BUILD_JOBS=1` on a busy machine. Run the tool build again after cleaning the desktop build directory.

```sh
scripts/desktop-tools.sh
./gradlew -PdesktopOnly -PbundleDesktopTools -PdesktopAppCds :desktop:test :desktop:createDistributable
desktop/build/compose/binaries/main/app/Listen/bin/Listen
```

The Linux release uses `-PdesktopAppCds` to cache classes for faster startup. This step needs musl-gcc, Xvfb, xauth, dbus-run-session, gdbus and timeout. It starts a private session with an empty profile, then adds the class archive and a small launcher to the image. It works when you move the folder. The JVM can still start normally if sharing is unavailable. Omit the flag for an ordinary development image.

Create the portable archive under `dist/` with `scripts/desktop-linux-archive.sh`. Build a Debian installer with `./gradlew -PdesktopOnly -PbundleDesktopTools -PdesktopAppCds :desktop:packageDeb` on Linux with `dpkg-deb` installed. The [desktop workflow](../.github/workflows/desktop.yml) uses [Compose native distributions](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html). Source archives, build flags, licenses and notices for the bundled tools are under `Listen/lib/app/resources/notices` on Linux.

### Verify the Linux build

The regular suite uses temporary profiles, loopback connections and generated non-musical audio. For full Linux coverage run the system media tests on a private session bus. The packaged smoke test uses a separate display, temporary data and a private ALSA output. It checks a second launch, window grouping, keyboard navigation and focus, playback of generated silence, media controls, right-click file export, seeking and a paused queue after restart. It needs Xvfb, xauth, Openbox, xdotool, xprop, dbus-run-session, gdbus, ImageMagick and Python 3.

```sh
dbus-run-session --config-file=scripts/desktop-test-bus.conf -- env LISTEN_TEST_MPRIS=1 ./gradlew -PdesktopOnly -PbundleDesktopTools :desktop:test
scripts/desktop-smoke.sh
```

To exercise both sides of QR pairing on one Linux machine, run `scripts/desktop-lan-smoke.sh` after creating the bundled application image. It uses unprivileged user and network namespaces, iproute2, zbarimg and a full system FFmpeg. Two temporary profiles connect over a virtual Ethernet pair with no external route. The test feeds a video of the first window to the second scanner, checks both SQLite databases, then exchanges the roles and verifies new changes. It never opens a real camera. The Linux workflow runs this check when the runner allows network namespaces.

For a larger local test, run `LISTEN_TEST_LARGE_LIBRARY=1 scripts/desktop-lan-smoke.sh`. It adds 5,000 generated tracks and 50 playlists on each side, then verifies the playlist position, favourite status, resume position and listening history of every generated entry after both exchanges.

Screenshots and startup traces from the launch test go to `desktop/build/smoke`. Set `LISTEN_STARTUP_TRACE=1` to log the time from the desktop entry point to the first Compose content frame. JVM launcher overhead and the display compositor are outside that measurement.
