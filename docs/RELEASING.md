# Releasing

Listen updates itself from the GitHub Releases of a **public** repo (unauthenticated API, no key).
Release APKs are split per ABI; the updater downloads the one matching the device, checks that it is
signed with the **same key** as the installed app (and has a higher versionCode), then hands it to the
system installer.

1. **Bump the version** in `app/build.gradle.kts`: increase `versionCode` (integer, always grows) and set
   `versionName` (semver, e.g. `1.1.0` or `1.2.0-beta.1`). Each ABI APK gets `versionCode * 10 + abi`
   (armeabi-v7a 1, arm64-v8a 2, x86_64 4), so never lower `versionCode`.
2. **Build and publish on GitHub Actions** (preferred): add notes as `docs/release-notes/v<version>.md`
   (optional), commit, then push a tag: `git tag v1.1.0 && git push origin v1.1.0`.
   `.github/workflows/release.yml` checks the tag matches `versionName`, runs the tests, builds the signed
   APKs and creates release `v<version>`. Versions with a `-` (`1.2.0-beta.1`) become pre-releases.
   It signs with the repo secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`
   and `RELEASE_KEY_PASSWORD`; every release must use the same key, or installed apps refuse the update.
   A failed run can be retried from the Actions tab (Run workflow, with the tag).
   - **Locally instead**: `scripts/release.sh 1.1.0 Ember2819/yt-listen` needs `keystore.properties` at the
     repo root (gitignored) pointing at the release keystore. It writes `dist/listen-<version>-<abi>.apk` +
     `SHA256SUMS` and, with an authenticated [`gh`](https://cli.github.com), creates the release
     (`--notes-file notes.md`, `--prerelease`, `--draft` are supported).
3. **Point the app at the repo**: Settings → Updates → GitHub repository (`owner/repo` or a github.com link).
   To ship a default, set `DEFAULT_UPDATE_REPO` in `app/build.gradle.kts`.

The app checks daily (Wi-Fi or mobile data) while "Check automatically" is on and notifies once per new
version; "Include pre-releases" also offers releases marked pre-release or tagged `-beta`/`-rc`.
Debug builds (`dev.ytlisten.debug`) can check, but release APKs install as a separate app, so they never
install over a debug build.

## Database and settings across updates

The Room schema is versioned in `app/schemas/` and there is no destructive fallback, so an update can't
wipe the library. To change the schema, follow the steps in `app/src/main/java/dev/ytlisten/data/Migrations.kt`;
`./gradlew :app:testDebugUnitTest` fails if a step has no migration or the shipped v1 schema changed.

## Verifying a release build (R8)

Release builds are shrunk with R8 (`app/proguard-rules.pro`). `./gradlew :app:assembleProbe` builds the same
shrunk code plus the adb engine probe as `dev.ytlisten.probe`, to exercise search, downloads, yt-dlp and
playback on a device without the UI:

    adb install -r app/build/outputs/apk/probe/app-x86_64-probe.apk
    adb shell am broadcast -n dev.ytlisten.probe/dev.ytlisten.debug.EngineProbeReceiver -a dev.ytlisten.debug.PROBE --es cmd search --es arg "lofi"
    adb logcat -s EngineProbe
