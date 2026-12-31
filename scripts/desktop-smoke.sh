#!/usr/bin/env bash
# Exercise the packaged launcher, native render surface and keyboard using a private display and profile.
set -euo pipefail
cd "$(dirname "$0")/.."
app=${1:-desktop/build/compose/binaries/main/app/Listen/bin/Listen}
out=${2:-desktop/build/smoke}
mkdir -p "$out"
if [[ ! -x "$app" ]]; then echo "Build :desktop:createDistributable first." >&2; exit 1; fi
for tool in xvfb-run openbox xdotool xprop dbus-run-session gdbus import identify python3; do
    command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 1; }
done
bin=$(dirname "$(realpath -- "$app")")
resources="$bin/../lib/app/resources"
if [[ -d "$resources/bin" ]]; then
    "$resources/bin/ffmpeg" -nostdin -loglevel error -f lavfi -i anullsrc -t 0.1 -f null -
    "$resources/bin/yt-dlp" --ignore-config --no-plugin-dirs --version
fi
# Never type into a developer's display, take a screenshot of their windows, or use an existing library.
unset WAYLAND_DISPLAY WAYLAND_SOCKET XDG_CURRENT_DESKTOP DESKTOP_SESSION
unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE _JAVA_AWT_WM_NONREPARENTING
export XDG_SESSION_TYPE=x11
xvfb-run -a -s '-screen 0 1440x1024x24 -nolisten tcp' \
    dbus-run-session --config-file=scripts/desktop-test-bus.conf -- bash -s -- "$app" "$out" "$bin" <<'SMOKE'
set -Eeuo pipefail
app=$1
out=$2
bin=$3
profile=$(mktemp -d)
export LISTEN_DATA_DIR="$profile" LISTEN_STARTUP_TRACE=1 GSETTINGS_BACKEND=memory
export SKIKO_RENDER_API=SOFTWARE
export HOME="$profile" XDG_CONFIG_HOME="$profile/config" XDG_CACHE_HOME="$profile/cache"
export XDG_DATA_HOME="$profile/share" XDG_RUNTIME_DIR="$profile/runtime"
mkdir -p "$XDG_RUNTIME_DIR"
# Java's focus proxy needs a window manager to handle keyboard events correctly.
printf '<openbox_config xmlns="http://openbox.org/3.4/rc"><theme><name>Clearlooks</name></theme></openbox_config>\n' >"$profile/rc.xml"
openbox --sm-disable --config-file "$profile/rc.xml" >"$out/openbox.log" 2>&1 &
wm=$!
# Feed Java Sound to a paced pipe. A plain ALSA null sink plays whole albums instantly.
mkfifo "$profile/playback.pcm"
printf 'pcm.!default { type file slave.pcm { type null } file "%s/playback.pcm" format "raw" }\n' "$profile" >"$profile/asound.conf"
export ALSA_CONFIG_PATH="$profile/asound.conf"
python3 - "$profile" <<'CLOCK' &
import pathlib, sys, time
profile = pathlib.Path(sys.argv[1])
while True:
    with (profile / "playback.pcm").open("rb", buffering=0) as stream:
        started = time.monotonic()
        count = 0
        while block := stream.read(3840):
            count += len(block)
            time.sleep(max(0, started + count / 192000 - time.monotonic()))
        if count:
            (profile / "bytes").write_text(str(count))
CLOCK
reader=$!
pid=
cleanup() {
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
    kill "$wm" "$reader" 2>/dev/null || true
    rm -rf "$profile"
}
trap cleanup EXIT
trap 'cat "$out"/*.log >&2' ERR

export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Duser.home=\"$HOME\" -Dsun.java2d.uiScale=1"
archive="$bin/../lib/app/launch.jsa"
if [[ -f "$archive" ]]; then
    export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:-} -Xlog:cds=info"
    test -x "$bin/ListenHost"
fi

start() {
    log="$out/$1.log"
    local launched
    launched=$(date +%s%3N)
    "$app" >"$log" 2>&1 &
    pid=$!
    for i in {1..300}; do
        kill -0 "$pid"
        id=$(xdotool search --onlyvisible --name '^Listen$' 2>/dev/null | head -1 || :)
        if [[ -n "$id" ]]; then
            kill -0 "$wm"
            timeout 3 xdotool windowactivate --sync "$id"
            if grep -q 'Listen first content' "$log"; then break; fi
        fi
        sleep .1
    done
    grep 'Listen first content' "$log"
    if [[ -f "$archive" ]]; then
        grep -q 'Mapped dynamic region' "$log"
    fi
    [[ -n "$id" ]]
    echo "$1 launch to visible content (including launcher and polling) $(( $(date +%s%3N) - launched )) ms"
}

snap() {
    sleep 1.15
    kill -0 "$pid"
    xdotool getwindowgeometry "$id" >/dev/null
    timeout 10 import -silent -window "$id" "$out/$1.png"
    test -s "$out/$1.png"
}

quit() {
    xdotool key ctrl+q
    for i in {1..150}; do
        if ! kill -0 "$pid" 2>/dev/null; then break; fi
        sleep .1
    done
    if kill -0 "$pid" 2>/dev/null; then
        echo "Shutdown timed out" >&2
        kill -QUIT "$pid" 2>/dev/null || true
        sleep .5
        return 1
    fi
    wait "$pid"
    pid=
    if grep -Eq 'Exception in thread|OutOfMemoryError|NoClassDefFoundError' "$log"; then return 1; fi
}

geometry() {
    xdotool getwindowgeometry "$id" | awk '/Geometry:/ {print $2}'
}

check_restored_size() {
    for i in {1..25}; do
        if [[ $(geometry) == "$1" ]]; then return; fi
        sleep .1
    done
    echo "Window changed from $1 to $(geometry) across restart" >&2
    return 1
}

start fresh
snap home
xprop -id "$id" WM_CLASS | grep -F '"dev-ytlisten-MainKt"'
# Verify the native runtime contains both the session-bus transport and its JDK modules.
bus=org.mpris.MediaPlayer2.Listen
gdbus wait --session --timeout 15 "$bus"
media() {
    gdbus call --session --dest "$bus" --object-path /org/mpris/MediaPlayer2 --method "$@"
}
media org.freedesktop.DBus.Properties.Get org.mpris.MediaPlayer2 Identity | grep -q Listen
media org.freedesktop.DBus.Properties.Get org.mpris.MediaPlayer2 DesktopEntry | grep -Fq dev.ytlisten.Listen
media org.freedesktop.DBus.Properties.Set org.mpris.MediaPlayer2.Player Volume '<0.5>'
media org.freedesktop.DBus.Properties.Get org.mpris.MediaPlayer2.Player Volume | grep -q '0.5'
xdotool key ctrl+3
snap library-initial
media org.mpris.MediaPlayer2.Raise
sleep .45
xdotool key ctrl+f
snap search-raised
# The second instance must hand ownership back and exit without opening another Room database.
timeout 12 "$app" >"$out/second.log" 2>&1
kill -0 "$pid"
timeout 3 xdotool windowactivate --sync "$id"
xdotool key ctrl+3
snap library
xdotool key --delay 50 ctrl+f
snap search
xdotool key ctrl+comma
snap settings
xdotool key ctrl+d
snap device-sync
xdotool key Escape
sleep .45
xdotool key F1
snap shortcuts
# Test focus both before and after Raise and a second launch, without a mouse click.
previous=home
for screen in library-initial search-raised library search settings device-sync shortcuts; do
    if [[ $(identify -format '%#' "$out/$previous.png") == "$(identify -format '%#' "$out/$screen.png")" ]]; then
        echo "Shortcut did not open $screen" >&2
        exit 1
    fi
    previous=$screen
done
xdotool key Escape
sleep .45
xdotool windowsize "$id" 1050 680
xdotool key ctrl+1
snap wide
wide_size=$(geometry)
[[ "$wide_size" == 1050x680 ]]
quit

python3 - "$profile" <<'PY'
import pathlib, sqlite3, sys, wave
root = pathlib.Path(sys.argv[1])
audio = root / "audio"
audio.mkdir(exist_ok=True)
with sqlite3.connect(root / "ytlisten.db") as db:
    assert db.execute("PRAGMA user_version").fetchone()[0] == 4
    assert db.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
    assert db.execute("SELECT COUNT(*) FROM tracks").fetchone()[0] == 0
    # No remote URLs, credentials or external audio. Use one minute of generated silence per track.
    for n, title in enumerate(("Field recording", "Voice memo", "Studio notes")):
        file = audio / f"nd.example{n}.wav"
        with wave.open(str(file), "wb") as samples:
            samples.setparams((1, 2, 11025, 0, "NONE", "not compressed"))
            samples.writeframes(bytes(2 * 11025 * 60))
        db.execute("""INSERT INTO tracks (id,title,channelName,durationSec,addedAt,
            downloadState,progress,fileSizeBytes,playCount,lastPositionMs,favorite,localPath,mimeType)
            VALUES(?,?,'Sample library',60,?,'DONE',1,?,0,0,?,?,'audio/wav')""",
            (file.stem, title, 1700000000000 - n, file.stat().st_size, int(n == 0), str(file)))
PY
start restored
check_restored_size "$wide_size"
gdbus wait --session --timeout 15 "$bus"
media org.freedesktop.DBus.Properties.Get org.mpris.MediaPlayer2.Player Volume | grep -q '0.5'
xdotool windowsize "$id" 398 790
xdotool key ctrl+3
snap populated
player_property() {
    media org.freedesktop.DBus.Properties.Get org.mpris.MediaPlayer2.Player "$1"
}
wait_status() {
    for i in {1..80}; do
        if [[ $(player_property PlaybackStatus) == *"$1"* ]]; then return 0; fi
        sleep .125
    done
    echo "Timed out waiting for $1" >&2
    return 1
}
position() {
    player_property Position | sed -nE 's/.*int64 ([0-9]+).*/\1/p'
}
# Use Play all on the compact Library screen, then query the exported system player.
xdotool mousemove --window "$id" 98 242 click 1
wait_status Playing
sleep 1
media org.mpris.MediaPlayer2.Player.Pause
wait_status Paused
sleep .5
paused=$(position)
(( paused > 0 ))
test -s "$profile/bytes"
(( $(cat "$profile/bytes") > 0 ))
player_property Metadata | grep -q 'Field recording'
# Spaces in the local filter must leave the player alone.
xdotool mousemove --window "$id" 140 175 click 1
xdotool type --delay 60 'Field recording'
snap filtered
wait_status Paused
[[ $(position) == "$paused" ]]
# Right-click the filtered result and choose Share audio file. Accept the
# default save destination, which must be the temporary home, even under /opt.
xdotool mousemove --window "$id" 140 362 click 3
snap track-actions
xdotool mousemove --window "$id" 115 459 click 1
dialog=
for i in {1..60}; do
    dialog=$(xdotool search --onlyvisible --name 'Save audio as' 2>/dev/null | head -1 || :)
    if [[ -n "$dialog" ]]; then break; fi
    sleep .15
done
test -n "$dialog"
timeout 3 xdotool windowactivate --sync "$dialog"
sleep .5
xdotool key Return
for i in {1..60}; do
    if [[ -s "$HOME/Field recording.wav" ]]; then break; fi
    sleep .15
done
cmp "$profile/audio/nd.example0.wav" "$HOME/Field recording.wav"
timeout 3 xdotool windowactivate --sync "$id"
xdotool key ctrl+1
sleep .65
xdotool key ctrl+shift+Right
sleep .6
bookmark=$(position)
(( bookmark == paused + 10000000 ))
xdotool key ctrl+p
snap now-playing
xdotool key Escape
sleep .55
xdotool windowsize "$id" 360 490
xdotool key ctrl+d
snap compact-sync
compact_size=$(geometry)
[[ "$compact_size" == 360x490 ]]
xdotool key Escape
sleep .45
quit
test -s "$profile/window.properties"
start queue
check_restored_size "$compact_size"
gdbus wait --session --timeout 15 "$bus"
wait_status Paused
[[ $(position) == "$bookmark" ]]
player_property Metadata | grep -q 'Field recording'
xdotool key space
wait_status Playing
xdotool key space
wait_status Paused
quit
echo "Launch, MPRIS, single instance, navigation, restored window sizes, offline audio, file export, persisted queue and clean shutdown passed."
SMOKE
