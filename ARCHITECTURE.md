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

## Updates & releases
`update/` implements `UpdateManager` against GitHub Releases of a public repo set in Settings (no API key).
APKs are only installed if they are the same package, signed with the same key, and a higher versionCode.
Release signing comes from `keystore.properties` (gitignored). Per-ABI versionCode = base × 10 + ABI index.
Publish with `scripts/release.sh <version> [owner/repo]` (see README).

## Database
Room schema v1 is the shipped baseline (`app/schemas/`). Never use destructive fallback: add a `Migration` in
`data/Migrations.kt` for every version bump; `MigrationsTest` enforces this.
