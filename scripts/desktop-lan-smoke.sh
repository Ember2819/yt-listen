#!/usr/bin/env bash
# Pair two packaged Linux apps through an isolated virtual Ethernet cable.
# The scanning app sees a video of the other window. Neither app can reach the real LAN.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
app=$(realpath -- "${1:-desktop/build/compose/binaries/main/app/Listen/bin/Listen}")
for tool in unshare ip xvfb-run openbox xdotool dbus-run-session import zbarimg ffmpeg python3; do
    command -v "$tool" >/dev/null || { echo "Missing $tool" >&2; exit 1; }
done
export CAMERA_DECODER="$(dirname "$app")/../lib/app/resources/bin/ffmpeg"
test -x "$app" && test -x "$CAMERA_DECODER" || { echo "Build with -PbundleDesktopTools first" >&2; exit 1; }
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export HOME="$work" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache"
export XDG_DATA_HOME="$work/share" XDG_RUNTIME_DIR="$work/runtime" XDG_SESSION_TYPE=x11
export LISTEN_STARTUP_TRACE=1 GSETTINGS_BACKEND=memory SKIKO_RENDER_API=SOFTWARE
export JAVA_TOOL_OPTIONS="-Duser.home=\"$work\" -Dsun.java2d.uiScale=1 -XX:ActiveProcessorCount=1"
export ALSA_CONFIG_PATH="$work/asound.conf"
printf 'pcm.!default { type null }\n' >"$ALSA_CONFIG_PATH"
mkdir -p "$XDG_RUNTIME_DIR" "$work/first" "$work/second"
unset WAYLAND_DISPLAY WAYLAND_SOCKET XDG_CURRENT_DESKTOP DESKTOP_SESSION DBUS_SESSION_BUS_ADDRESS
unset XMODIFIERS GTK_IM_MODULE QT_IM_MODULE _JAVA_AWT_WM_NONREPARENTING
export LISTEN_FFMPEG="$work/capture" LISTEN_CAMERA=/dev/video999
cat >"$LISTEN_FFMPEG" <<'CAPTURE'
#!/usr/bin/env bash
set -eu
# Replace just the camera device. Keep the app's actual bundled decoder, filters and QR reader.
if [[ ${4:-} == -f && ${5:-} == v4l2 && ${7:-} == /dev/video999 ]]; then
    shift 7
    touch "$HOME/camera.started"
    exec "$CAMERA_DECODER" -nostdin -loglevel error -re -stream_loop -1 -i "$HOME/camera.mov" "$@" 2>"$HOME/camera.log"
fi
# Fail closed even with an older app that ignores LISTEN_CAMERA.
exit 1
CAPTURE
chmod 700 "$LISTEN_FFMPEG"
export bus="$PWD/scripts/desktop-test-bus.conf" app
export samples=0
if [[ ${LISTEN_TEST_LARGE_LIBRARY:-0} == 1 ]]; then samples=5000; fi
timeout -k 3 230 unshare --user --map-root-user --net --pid --fork --mount-proc \
    xvfb-run -a -s '-screen 0 1360x930x24 -nolisten tcp' \
    dbus-run-session --config-file="$bus" -- bash -s <<'PAIR'
set -euo pipefail
cd "$HOME"
ip link set lo up
ip link add listen0 type veth peer name listen1
ip addr add 192.168.52.1/24 dev listen0
ip link set listen0 up
printf '<openbox_config xmlns="http://openbox.org/3.4/rc"><theme><name>Clearlooks</name></theme></openbox_config>\n' >rc.xml
openbox --sm-disable --config-file "$HOME/rc.xml" >wm.log 2>&1 &
wm=$!
export LISTEN_DATA_DIR="$HOME/first"
"$app" >first.log 2>&1 &
first=$!
ready() {
    for i in {1..300}; do
        if grep -q 'Listen first content' "$1.log" && [[ -s "$1/ytlisten.db" ]]; then
            sleep .8
            return 0
        fi
        sleep .1
    done
    echo "$1 did not start" >&2
    tail -10 "$1.log" >&2
    exit 1
}
ready first
one=$(xdotool search --onlyvisible --name '^Listen$' | head -1)
xdotool windowmove "$one" 70 40 windowsize "$one" 446 770

# Enter the second private network before handing it the other end of the virtual cable.
unshare --net -- bash -eu -c '
    touch second/ready
    until ip link show listen1 >/dev/null 2>&1; do sleep .05; done
    ip link set lo up
    ip addr add 192.168.52.2/24 dev listen1
    ip link set listen1 up
    export LISTEN_DATA_DIR="$HOME/second"
    exec dbus-run-session --config-file="$bus" -- "$app"
' >second.log 2>&1 &
second=$!
until [[ -e second/ready ]]; do kill -0 "$second"; sleep .05; done
ip link set listen1 netns "$second"
ready second
two=$(xdotool search --onlyvisible --name '^Listen$' | grep -vx "$one" |head -1)
xdotool windowmove "$two" 730 40 windowsize "$two" 446 770

# Separate local data lets the assertions distinguish a merge from a one-way copy.
seed() {
    python3 - "$1" "$2" "$samples" <<'PY'
import sqlite3, sys, uuid
label, i, samples = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
key = f"nd.lan_{i}"
with sqlite3.connect(f"file:{label}/ytlisten.db?mode=rw", uri=True) as db:
    db.execute("""INSERT INTO tracks (id,title,channelName,durationSec,addedAt,downloadState,
        progress,fileSizeBytes,playCount,lastPositionMs,favorite)
        VALUES(?,?,?,60,?,'STREAMING',0,0,?,0,1)""",(key, key, label, 1700000000000+i, i))
    db.execute("INSERT INTO listening VALUES (20010,?,?,?,1000,?)", (key, key, label, i))
    db.execute("INSERT INTO playlists (name,createdAt,syncId) VALUES (?,?,?)",(key,1700000000000+i,str(uuid.uuid4())))
    db.execute("INSERT INTO playlist_tracks VALUES (last_insert_rowid(),?,0)", (key,))
    # On the return trip only the single new track above should be added.
    if samples and i <= 2:
        offset = (i - 1) * samples
        numbers = range(offset + 1, offset + samples + 1)
        db.executemany("""INSERT INTO tracks (id,title,channelName,durationSec,addedAt,downloadState,
            progress,fileSizeBytes,playCount,lastPositionMs,favorite)
            VALUES (?,?,?,?,?,'STREAMING',0,0,?,?,?)""", (
            (f"sample{k:05d}", f"Sample {k:05d}", f"Collection {k%337:03d}", 180 + k%180,
             1766000000000 + k, k%80, k*11, k%23 == 0) for k in numbers))
        db.executemany("INSERT INTO listening VALUES (?,?,?,?,?,?)", (
            (20010 + k%41, f"sample{k:05d}", f"Sample {k:05d}", f"Collection {k%337:03d}", k*47, k%80)
            for k in numbers))
        for start in range(offset, offset + samples, 100):
            playlist = db.execute("INSERT INTO playlists (name,createdAt,syncId) VALUES (?,?,?)",
                                  (f"List {start//100}", 1766000000000 + start, str(uuid.uuid4()))).lastrowid
            db.executemany("INSERT INTO playlist_tracks VALUES (?,?,?)", (
                (playlist, f"sample{start+pos+1:05d}", pos) for pos in range(100)))
PY
}
seed first 1
seed second 2
open_sync() {
    xdotool windowactivate --sync "$1" key ctrl+d
    sleep .85
}
pair() {
    open_sync "$1"
    xdotool mousemove --window "$1" 125 608 click 1
    for i in {1..20}; do
        sleep .35
        import -silent -window "$1" display.png
        if zbarimg -q --raw display.png 2>/dev/null | grep -q '^listen:1:192\.168\.52\.'; then break; fi
    done
    zbarimg -q --raw display.png 2>/dev/null | grep -q '^listen:1:192\.168\.52\.' || { echo "No pairing code" >&2; exit 1; }
    # Present the full, uncropped application window to the simulated camera.
    ffmpeg -nostdin -loglevel error -y -threads 1 -filter_threads 1 -loop 1 -framerate 12 -i display.png \
        -vf 'scale=-2:720,pad=1280:720:(ow-iw)/2:(oh-ih)/2:white' -an -frames:v 6 -c:v mjpeg -q:v 2 -threads 1 camera.mov
    rm -f camera.started camera.log
    open_sync "$2"
    xdotool mousemove --window "$2" 125 663 click 1
    for i in {1..50}; do
        [[ -e camera.started ]] && break
        sleep .1
    done
    [[ -e camera.started ]] || { echo "The scanner did not open the simulated camera" >&2; exit 1; }
    python3 - "$3" "$samples" <<'PY'
import sqlite3, sys, time
n, samples = int(sys.argv[1]), 2 * int(sys.argv[2])
total = n + samples
for _ in range(850 if samples else 150):
    counts = []
    for side in ('first','second'):
        with sqlite3.connect(f"file:{side}/ytlisten.db?mode=ro", uri=True) as db:
            counts.append(db.execute("SELECT count(*) FROM tracks").fetchone()[0])
    if counts == [total, total]: break
    time.sleep(.1)
else:
    from pathlib import Path
    if Path("camera.log").exists(): print(Path("camera.log").read_text()[-400:])
    raise SystemExit(f"Expected {total} tracks on both devices, got {counts}")
numbers = range(1, samples + 1)
plays = n*(n+1)//2 + sum(k%80 for k in numbers)
expected = [(f"sample{k:05d}", f"List {(k-1)//100}", (k-1)%100, k%80, k*11, k%23 == 0,
             20010 + k%41, k*47, k%80) for k in numbers]
for side in ('first','second'):
    with sqlite3.connect(f"file:{side}/ytlisten.db?mode=ro", uri=True) as db:
        assert db.execute("PRAGMA integrity_check").fetchone() == ('ok',)
        assert db.execute("PRAGMA foreign_key_check").fetchall() == []
        assert db.execute("SELECT count(*),sum(plays),sum(listenedMs) FROM listening").fetchone() == (
            total, plays, n*1000 + 47*sum(numbers))
        assert db.execute("SELECT sum(playCount),sum(lastPositionMs),sum(favorite) FROM tracks").fetchone() == (
            plays, 11*sum(numbers), n + samples//23)
        assert db.execute("SELECT count(*) FROM playlists").fetchone() == (n + samples//100,)
        assert db.execute("SELECT count(*) FROM playlist_tracks").fetchone() == (total,)
        assert db.execute("SELECT count(*) FROM playlist_tracks t JOIN playlists p ON p.id=t.playlistId WHERE p.name=t.trackId").fetchone() == (n,)
        actual = db.execute("""SELECT t.id, p.name, r.position, t.playCount, t.lastPositionMs, t.favorite,
                   h.day, h.listenedMs, h.plays FROM tracks t
            JOIN playlist_tracks r ON t.id=r.trackId JOIN playlists p ON r.playlistId=p.id
            JOIN listening h ON t.id=h.trackId WHERE t.id LIKE 'sample%' ORDER BY t.id""").fetchall()
        assert actual == expected, f"Playlist order or track history changed on {side}"
print(f"Both profiles contain {total} tracks with matching favourites, playlist order and history.")
PY
    if (( samples )); then sleep 1.8; else sleep .5; fi
    xdotool windowactivate --sync "$2" key Escape
    xdotool windowactivate --sync "$1" key Escape
    sleep .65
}
pair "$one" "$two" 2
seed second 3
pair "$two" "$one" 3
xdotool windowactivate --sync "$two" key ctrl+q
xdotool windowactivate --sync "$one" key ctrl+q
wait "$first"
wait "$second"
kill "$wm" || true
echo "QR scanning, exchange and role reversal passed on a private virtual LAN."
PAIR
