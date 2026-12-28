#!/usr/bin/env bash
# Package the actual, smoke-tested application image. A second jpackage pass makes
# the bundled media tools non-executable on Linux and recycles a different image.
set -euo pipefail
umask 022
cd "$(dirname "$0")/.."
version=${1:?Missing package version}
case "$(uname -m)" in
    x86_64|amd64) arch=amd64 ;;
    aarch64|arm64) arch=arm64 ;;
    *) echo "Unsupported Debian architecture" >&2; exit 1 ;;
esac
[[ $version =~ ^[0-9]+(\.[0-9]+){2}$ ]] || { echo "Invalid package version" >&2; exit 1; }
base="$PWD/desktop/build/compose/binaries/main"
image="$base/app/Listen"
out="$base/deb/listen_${version}-1_${arch}.deb"
mkdir -p "$base/deb"
stage=$(mktemp -d "$base/deb/.stage-XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
root="$stage/root"
id=dev.ytlisten.Listen
mkdir -p "$root"/{DEBIAN,opt,usr/bin,usr/share/applications,usr/share/doc/listen}
cp -a --reflink=auto "$image" "$root/opt/listen"
app="$root/opt/listen"
test -x "$app/bin/Listen"
test -x "$app/lib/runtime/lib/jspawnhelper"
extra=
if [[ -d "$app/lib/app/resources/bin" ]]; then
    test -x "$app/lib/app/resources/bin/ffmpeg"
    test -x "$app/lib/app/resources/bin/yt-dlp"
else
    extra=", ffmpeg, yt-dlp"
fi
ln -s /opt/listen/bin/Listen "$root/usr/bin/listen"
install -Dm644 "$app/lib/Listen.png" "$root/usr/share/icons/hicolor/256x256/apps/$id.png"
install -m644 LICENSE "$root/usr/share/doc/listen/copyright"
cat >"$root/usr/share/applications/$id.desktop" <<ENTRY
[Desktop Entry]
Type=Application
Name=Listen
GenericName=Audio Player
Comment=Play and manage your audio library
Exec=/opt/listen/bin/Listen %u
Icon=$id
StartupWMClass=dev-ytlisten-MainKt
Terminal=false
Categories=AudioVideo;Audio;Player;
Keywords=Audio;Music;Library;Playlists;
ENTRY
if command -v desktop-file-validate >/dev/null; then
    desktop-file-validate "$root/usr/share/applications/$id.desktop"
fi
cat >"$root/DEBIAN/control" <<CONTROL
Package: listen
Version: $version-1
Section: sound
Priority: optional
Architecture: $arch
Maintainer: Listen contributors <Ember2819@users.noreply.github.com>
Homepage: https://github.com/Ember2819/yt-listen
Installed-Size: $(du -sk "$root" | cut -f1)
Depends: libc6 (>= 2.31), libstdc++6, libasound2t64 | libasound2, libfontconfig1, libgl1, libx11-6, libxext6, libxi6, libxrender1, libxtst6, zlib1g, xdg-utils, util-linux, procps$extra
Recommends: libgtk-3-0t64 | libgtk-3-0, dbus-bin | dbus, libglib2.0-bin
Description: Audio player with offline listening and local device sync
 Search, play and organise tracks and playlists. Exchange library changes
 and listening stats with another device on the same local network.
CONTROL
DPKG_DEB_THREADS_MAX=1 dpkg-deb --root-owner-group -Zgzip -z6 --build "$root" "$stage/listen.deb"
mv -f -- "$stage/listen.deb" "$out"
echo "Created $out"
