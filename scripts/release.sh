#!/usr/bin/env bash
# Builds signed release APKs and (optionally) publishes them as a GitHub release.
#
#   scripts/release.sh <version> [owner/repo] [--notes-file FILE] [--prerelease] [--draft]
#
# - <version> must equal versionName in app/build.gradle.kts (the script never edits it; bump
#   versionCode + versionName yourself first). A leading "v" is accepted.
# - Outputs dist/listen-<version>-<abi>.apk (+ SHA256SUMS).
# - With [owner/repo] and the GitHub CLI (`gh`, authenticated), creates a release for the existing
#   remote tag v<version>. Push the tag for the commit you are building before publishing.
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

OUT=app/build/outputs/apk/release
DIST=dist
BUILD_APKS=()
RELEASE_APKS=()
for abi in arm64-v8a armeabi-v7a x86_64; do
  BUILD_APKS+=("$OUT/app-$abi-release.apk")
  RELEASE_APKS+=("listen-$VERSION-$abi.apk")
done

echo "==> Building Listen $VERSION (versionCode $GRADLE_CODE)"
./gradlew --quiet :app:testDebugUnitTest
# Require Gradle to produce each expected signed APK for this invocation.
rm -f -- "${BUILD_APKS[@]}"
./gradlew --quiet :app:assembleRelease

for apk in "${BUILD_APKS[@]}"; do
  if [[ ! -f "$apk" || ! -s "$apk" || -L "$apk" ]]; then
    echo "Expected a nonempty release APK at $apk." >&2
    exit 1
  fi
done

ASSETS=()
for name in "${RELEASE_APKS[@]}" SHA256SUMS; do
  asset="$DIST/$name"
  if [[ -L "$asset" || ( -e "$asset" && ! -f "$asset" ) ]]; then
    echo "Expected a regular file or an unused path at $asset." >&2
    exit 1
  fi
  ASSETS+=("$asset")
done

mkdir -p "$DIST"
STAGING="$(mktemp -d "$DIST/.release.XXXXXXXX")"
trap 'rm -rf -- "$STAGING"' EXIT
for i in "${!BUILD_APKS[@]}"; do
  cp -- "${BUILD_APKS[i]}" "$STAGING/${RELEASE_APKS[i]}"
done
(cd "$STAGING" && sha256sum "${RELEASE_APKS[@]}" > SHA256SUMS)
for name in "${RELEASE_APKS[@]}" SHA256SUMS; do
  mv -f -- "$STAGING/$name" "$DIST/$name"
done
ls -l -- "${ASSETS[@]}"

if [[ -z "$REPO" ]]; then
  echo "==> Done. Pass owner/repo to publish a GitHub release."
  exit 0
fi
if ! command -v gh >/dev/null 2>&1; then
  echo "==> gh (GitHub CLI) not found. Upload the files listed above to a release tagged v$VERSION by hand." >&2
  exit 0
fi

NOTES_ARGS=(--generate-notes)
[[ -n "$NOTES_FILE" ]] && NOTES_ARGS=(--notes-file "$NOTES_FILE")
echo "==> Creating release v$VERSION on $REPO"
gh release create "v$VERSION" "${ASSETS[@]}" \
  --repo "$REPO" --verify-tag --title "Listen $VERSION" "${NOTES_ARGS[@]}" "${EXTRA[@]}"
echo "==> Published. In the app: Settings → Updates → GitHub repository = $REPO"
