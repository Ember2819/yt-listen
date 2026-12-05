#!/usr/bin/env bash
# Builds signed release APKs and (optionally) publishes them as a GitHub release.
#
#   scripts/release.sh <version> [owner/repo] [--notes-file FILE] [--prerelease] [--draft]
#
# - <version> must equal versionName in app/build.gradle.kts (the script never edits it; bump
#   versionCode + versionName yourself first). A leading "v" is accepted.
# - Outputs dist/listen-<version>-<abi>.apk (+ SHA256SUMS).
# - With [owner/repo] and the GitHub CLI (`gh`, authenticated), creates release v<version> with the
#   APKs attached. The app's updater picks the APK matching the device ABI.
set -euo pipefail

usage() { sed -n '2,11p' "$0" | sed 's/^# \{0,1\}//'; exit 1; }
[[ $# -ge 1 ]] || usage

VERSION="${1#v}"; shift
REPO=""; NOTES_FILE=""; EXTRA=()
while [[ $# -gt 0 ]]; do
  case "$1" in
    --notes-file) NOTES_FILE="$2"; shift 2 ;;
    --prerelease) EXTRA+=(--prerelease); shift ;;
    --draft) EXTRA+=(--draft); shift ;;
    -h|--help) usage ;;
    -*) echo "Unknown option $1" >&2; usage ;;
    *) REPO="$1"; shift ;;
  esac
done

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

GRADLE_VERSION="$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1)"
GRADLE_CODE="$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' app/build.gradle.kts | head -1)"
if [[ "$GRADLE_VERSION" != "$VERSION" ]]; then
  echo "versionName in app/build.gradle.kts is '$GRADLE_VERSION', not '$VERSION'." >&2
  echo "Bump versionCode (now $GRADLE_CODE) and versionName there first." >&2
  exit 1
fi
if [[ ! -f keystore.properties ]]; then
  echo "keystore.properties is missing: release APKs would be debug-signed and couldn't update installed releases." >&2
  exit 1
fi

echo "==> Building Listen $VERSION (versionCode $GRADLE_CODE)"
./gradlew --quiet :app:testDebugUnitTest --tests 'dev.ytlisten.data.*' --tests 'dev.ytlisten.update.*'
./gradlew --quiet :app:assembleRelease

OUT=app/build/outputs/apk/release
DIST=dist
rm -rf "$DIST" && mkdir -p "$DIST"
shopt -s nullglob
apks=("$OUT"/app-*-release.apk)
[[ ${#apks[@]} -gt 0 ]] || { echo "No APKs in $OUT" >&2; exit 1; }
for apk in "${apks[@]}"; do
  abi="$(basename "$apk" | sed -E 's/^app-(.+)-release\.apk$/\1/')"
  cp "$apk" "$DIST/listen-$VERSION-$abi.apk"
done
(cd "$DIST" && sha256sum listen-*.apk > SHA256SUMS)
ls -l "$DIST"

if [[ -z "$REPO" ]]; then
  echo "==> Done. Pass owner/repo to publish a GitHub release."
  exit 0
fi
if ! command -v gh >/dev/null 2>&1; then
  echo "==> gh (GitHub CLI) not found; upload $DIST/* to a release tagged v$VERSION by hand." >&2
  exit 0
fi

NOTES_ARGS=(--generate-notes)
[[ -n "$NOTES_FILE" ]] && NOTES_ARGS=(--notes-file "$NOTES_FILE")
echo "==> Creating release v$VERSION on $REPO"
gh release create "v$VERSION" "$DIST"/listen-*.apk "$DIST/SHA256SUMS" \
  --repo "$REPO" --title "Listen $VERSION" "${NOTES_ARGS[@]}" "${EXTRA[@]}"
echo "==> Published. In the app: Settings → Updates → GitHub repository = $REPO"
