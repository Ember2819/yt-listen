# Releasing

## Linux desktop

The [Desktop workflow](../.github/workflows/desktop.yml) builds Linux on pull requests and can
also run manually. To prepare a desktop release, run it at the same revision as the Android tag.
Download the `listen-linux-x64` artifact, unpack it and run `sha256sum -c SHA256SUMS` from that
directory. Check both packages with the [Linux verification steps](DESKTOP.md#verify-the-linux-build).

Attach `listen-<version>-linux-x64.tar.gz` and `listen-<version>-linux-x64.deb` to the matching
release if shipping the desktop build. Rename the desktop checksum file to
`SHA256SUMS-linux-x64` to keep the Android checksums intact. The desktop updater uses the
platform and architecture in the filenames to select a release and opens its page in the browser.
The desktop workflow leaves publication to the maintainer.

## Android

Listen updates itself from the GitHub Releases of a **public** repo (unauthenticated API, no key).
The updater chooses the APK for the device’s ABI and checks its size and GitHub’s SHA-256 digest
when available. It asks Android to install the APK only if its package name and **signing key**
match the installed app and its version code is higher.

1. **Bump the version** in `app/build.gradle.kts` by increasing `versionCode` and setting
   `versionName` (semver, e.g. `1.1.0` or `1.2.0-beta.1`). Each ABI APK gets `versionCode * 10 + abi`
   (armeabi-v7a 1, arm64-v8a 2, x86_64 4), so never lower `versionCode`.
2. **Build and publish on GitHub Actions** by pushing a tag for the tested commit, such as
   `git tag v1.1.0 <commit> && git push origin v1.1.0`. Include `docs/release-notes/v<version>.md`
   in that commit for custom release notes. The workflow checks the tag against `versionName` and
   runs `scripts/release.sh` to run the full unit suite and build all three signed APKs. It verifies
   `SHA256SUMS` before publishing those APKs and the checksum file. Versions with a `-`
   (`1.2.0-beta.1`) become pre-releases.
   It signs with the repo secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`
   and `RELEASE_KEY_PASSWORD`. Every release must use the same key, or installed apps refuse the update.
   A failed run can be retried from the Actions tab (Run workflow, with the tag).
   - **Local builds** require a gitignored `keystore.properties` pointing at the release keystore.
     Run `scripts/release.sh 1.1.0` to write `dist/listen-<version>-<abi>.apk` and replace
     `dist/SHA256SUMS`. Gradle may fetch missing dependencies. Live provider tests are opt-in.
     Other versions and unrelated files in `dist/` stay in place.
   - **Manual publication** is available when the tag workflow is disabled. Push the tag for the exact
     commit you’re building. From a clean checkout of that commit, run `scripts/release.sh 1.1.0 Ember2819/yt-listen`
     with an authenticated [`gh`](https://cli.github.com). The command requires an existing remote tag
     and accepts `--notes-file notes.md`, `--prerelease` and `--draft`.
3. **Point the app at the repo** in Settings → Updates → GitHub repository (`owner/repo` or a github.com link).
   To ship a default, set `DEFAULT_UPDATE_REPO` in `app/build.gradle.kts`.

The app checks daily (Wi-Fi or mobile data) while "Check automatically" is on and notifies once per new
version. "Include pre-releases" also offers releases marked pre-release or tagged `-beta`/`-rc`.
Debug builds (`dev.ytlisten.debug`) can check, but release APKs install as a separate app, so they never
install over a debug build.

## Database and settings across updates

Room schemas live in `app/schemas/`. The app has no destructive fallback. Follow the steps in
`app/src/main/java/dev/ytlisten/data/Migrations.kt` when changing the database.
`./gradlew :app:testDebugUnitTest` checks for missing migration steps and guards the identity hashes
of schemas 1 through 4. When releasing a new schema, add its hash to `MigrationsTest`.

## Verifying a release build (R8)

Release builds are shrunk with R8 (`app/proguard-rules.pro`). `./gradlew :app:assembleProbe` builds the same
shrunk code plus the adb engine probe as `dev.ytlisten.probe`, to exercise search, downloads, yt-dlp and
playback on a device without the UI:

    adb install -r app/build/outputs/apk/probe/app-x86_64-probe.apk
    adb shell am broadcast -n dev.ytlisten.probe/dev.ytlisten.debug.EngineProbeReceiver -a dev.ytlisten.debug.PROBE --es cmd search --es arg "lofi"
    adb logcat -s EngineProbe
