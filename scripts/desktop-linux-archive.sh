#!/usr/bin/env bash
# Package a verified jpackage image. Run from any directory on Linux.
set -euo pipefail
cd "$(dirname "$0")/.."
case "$(uname -m)" in
    x86_64|amd64) arch=x64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) echo "Unsupported CPU" >&2; exit 1 ;;
esac
version=$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' app/build.gradle.kts | head -1)
test -n "$version"
image=desktop/build/compose/binaries/main/app
for path in bin/Listen lib/app/resources/bin/ffmpeg lib/app/resources/bin/yt-dlp lib/runtime/lib/jspawnhelper; do
    if [[ ! -x "$image/Listen/$path" ]]; then
        echo "Missing executable $path. Build :desktop:createDistributable with -PbundleDesktopTools first." >&2
        exit 1
    fi
done
out=${1:-dist}
mkdir -p -- "$out"
archive="$out/listen-$version-linux-$arch.tar.gz"
trap 'rm -f -- "$archive.part"' EXIT
tar --owner=0 --group=0 --numeric-owner --transform='s,^menu\.sh$,Listen/menu.sh,' \
    -czf "$archive.part" -C "$PWD/$image" Listen -C "$PWD/desktop/packaging/linux" menu.sh
mv -f -- "$archive.part" "$archive"
sha256sum "$archive"
