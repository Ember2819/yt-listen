#!/usr/bin/env bash
# Build a relocatable AppCDS archive using only the runtime and jars in this image.
set -euo pipefail
image=$(realpath -- "${1:?Pass the Linux application image}")
cd "$(dirname "$0")/.."
for tool in musl-gcc xvfb-run dbus-run-session gdbus timeout; do
    command -v "$tool" >/dev/null || { echo "Missing $tool for -PdesktopAppCds" >&2; exit 1; }
done

# HotSpot records the absolute build-time runtime location in the archive. Keep
# developer paths out of the package and train in a fresh, isolated profile.
# Avoid filling a memory-backed /tmp with a second full application image.
work=$(mktemp -d /var/tmp/listen-startup.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
root="$work/Listen"
cp -a --reflink=auto "$image" "$root"
if [[ ! -e "$root/bin/ListenHost" ]]; then mv "$root/bin/Listen" "$root/bin/ListenHost"; fi
musl-gcc -Wall -Wextra -Werror -Os -s -static -o "$root/bin/Listen" desktop/packaging/linux/launcher.c
sed 's@^app\.classpath=\$APPDIR/@app.classpath=@' "$root/lib/app/Listen.cfg" >"$root/lib/app/ListenHost.cfg"
grep -q '^app.classpath=[^$/]' "$root/lib/app/ListenHost.cfg"
base=lib/runtime/lib/server/classes.jsa
dynamic=lib/app/launch.jsa
rm -f -- "$root/$base" "$root/$dynamic"

unset WAYLAND_DISPLAY WAYLAND_SOCKET XDG_CURRENT_DESKTOP DESKTOP_SESSION XMODIFIERS
unset GTK_IM_MODULE QT_IM_MODULE _JAVA_AWT_WM_NONREPARENTING _JAVA_OPTIONS JDK_JAVA_OPTIONS
export XDG_SESSION_TYPE=x11 GSETTINGS_BACKEND=memory SKIKO_RENDER_API=SOFTWARE
export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
export XDG_DATA_HOME="$work/share" XDG_RUNTIME_DIR="$work/runtime" TMPDIR="$work/tmp"
export LISTEN_DATA_DIR="$work/profile" LISTEN_STARTUP_TRACE=1
export JAVA_TOOL_OPTIONS="-Duser.home=$HOME -Djava.io.tmpdir=$TMPDIR -XX:ActiveProcessorCount=2"
mkdir -m700 -p "$HOME" "$TMPDIR" "$XDG_RUNTIME_DIR" "$LISTEN_DATA_DIR"
printf 'pcm.!default { type null }\n' >"$work/asound.conf"
export ALSA_CONFIG_PATH="$work/asound.conf"
export app="$root/bin/Listen" archive="$root/$dynamic"
JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Xshare:dump -XX:SharedArchiveFile=$root/$base" \
    timeout -k 3 60 "$app" >"$work/base.log" 2>&1 || { tail -20 "$work/base.log" >&2; exit 1; }

# Use the same entry point and real first frame as an ordinary launch. The
# private bus has no service activation and cannot reach the user's MPRIS player.
xvfb-run -a -s '-screen 0 1360x900x24 -nolisten tcp' \
    dbus-run-session --config-file=scripts/desktop-test-bus.conf -- bash -s <<'TRAIN' || { tail -30 "$TMPDIR/startup.log" >&2; exit 1; }
set -euo pipefail
log="$TMPDIR/startup.log"
JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -XX:ArchiveClassesAtExit=$archive" \
    timeout -k 3 90 "$app" >"$log" 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
bus=org.mpris.MediaPlayer2.Listen
gdbus wait --session --timeout 45 "$bus"
for attempt in {1..200}; do
    if grep -q 'Listen first content' "$log"; then break; fi
    kill -0 "$pid"
    sleep .1
done
grep -q 'Listen first content' "$log"
gdbus call --session --dest "$bus" --object-path /org/mpris/MediaPlayer2 --method org.mpris.MediaPlayer2.Quit >/dev/null
wait "$pid"
trap - EXIT
TRAIN
test -s "$root/$base"
test -s "$root/$dynamic"
# HotSpot's default -Xshare:auto allows a regular launch if sharing is unavailable.
echo 'java-options=-XX:SharedArchiveFile=$APPDIR/launch.jsa' >>"$root/lib/app/ListenHost.cfg"
install -m444 "$root/$base" "$image/$base"
install -m444 "$root/$dynamic" "$image/$dynamic"
install -m644 "$root/lib/app/ListenHost.cfg" "$image/lib/app/"
install -m755 "$root/bin/ListenHost" "$image/bin/"
install -m755 "$root/bin/Listen" "$image/bin/"
echo "Created Linux startup archive"
