#!/usr/bin/env bash
# Captures screenshots of the debug build's DemoActivity (sample data, no network) on a running
# emulator or device. Used by .github/workflows/ui-preview.yml; works locally too:
#   scripts/ui-screenshots.sh [out-dir] [apk]
set -uo pipefail

OUT="${1:-screenshots}"
APK="${2:-app/build/outputs/apk/debug/app-x86_64-debug.apk}"
PKG=dev.ytlisten.debug
ACTIVITY="$PKG/dev.ytlisten.debug.DemoActivity"
mkdir -p "$OUT"

adb install -r -g "$APK"
# Keep the screen on and the status bar tidy for consistent shots.
adb shell svc power stayon true || true
adb shell settings put global sysui_demo_allowed 1 || true
adb shell am broadcast -a com.android.systemui.demo -e command enter >/dev/null || true
adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941 >/dev/null || true
adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false >/dev/null || true
adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false >/dev/null || true
# A slow CI emulator often reports the launcher as not responding; keep those dialogs out of shots.
adb shell settings put global hide_error_dialogs 1 || true
adb shell settings put secure anr_show_background 0 || true

dismiss_dialogs() {
  adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
  # An ANR dialog that is still up has focus: "Wait" keeps the launcher running.
  if adb shell dumpsys window 2>/dev/null | grep -q "mCurrentFocus=.*Application Not Responding"; then
    adb shell input keyevent KEYCODE_BACK || true
  fi
}

open_screen() {
  adb shell am force-stop "$PKG"
  adb logcat -c || true
  adb shell am start -W -n "$ACTIVITY" "$@" >/dev/null
}

shot() {
  dismiss_dialogs
  adb exec-out screencap -p > "$OUT/$1.png"
  echo "captured $1"
  # Keep any crash (and the app's errors) next to the screenshot that shows it.
  local crash
  crash="$(adb logcat -d -b crash 2>/dev/null)"
  if [[ -n "$crash" ]]; then
    echo "!! crash while capturing $1"
    { echo "=== $1"; echo "$crash"; } >> "$OUT/crashes.txt"
  fi
  { echo "=== $1"; adb logcat -d '*:E' 2>/dev/null | grep -v -E 'chatty|GoogleApiManager|Finsky|gms' | tail -n 80; } >> "$OUT/errors.txt"
}

# Taps the first element with exactly this text. A dump needs a quiet moment, so give it a few tries.
tap() {
  local at x1 y1 x2 y2
  for _ in 1 2 3 4 5 6; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
    at="$(adb shell cat /sdcard/ui.xml 2>/dev/null | grep -oE " text=\"$1\"[^>]*bounds=\"[^\"]*\"" | head -1 | grep -oE 'bounds="[^"]*"' | grep -oE '[0-9]+' | tr '\n' ' ')"
    read -r x1 y1 x2 y2 <<<"$at"
    if [[ -n "${y2:-}" ]]; then
      adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
      return 0
    fi
  done
  echo "!! nothing to tap: $1"
}

capture() {
  local name="$1" wait="$2"; shift 2
  open_screen "$@"
  sleep "$wait"
  shot "$name"
}

capture 01-home 6 --es screen home
capture 02-now-playing 10 --es screen player
sleep 0.35; shot 03-now-playing-spectrum
capture 04-library 8 --es screen library
capture 05-settings 8 --es screen settings
capture 18-sync 8 --es screen sync
capture 19-sync-code 8 --es screen sync-code --es theme light
capture 06-stats 8 --es screen stats
capture 07-channel 9 --es screen channel
tap "Livestreams"; sleep 3; shot 22-channel-livestreams
capture 23-now-playing-live 9 --es screen live
capture 18-x-account 9 --es screen x
tap "Livestreams"; sleep 2; shot 19-x-livestreams
capture 08-playlist 8 --es screen playlist
capture 09-empty 5 --es screen empty

# Search for an X account: pick the X chip, then type a username.
open_screen --es screen search
sleep 4
tap "X"; sleep 1
adb shell input text "slowharbour"
sleep 2; shot 20-search-x
adb shell input keyevent 66
sleep 5; shot 21-search-x-opened

# The chapter list, opened by its name under the seek bar. A dump needs a quiet moment, so give it a few tries.
open_screen --es screen player
sleep 8
for _ in 1 2 3 4 5 6; do
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 || true
  at="$(adb shell cat /sdcard/ui.xml 2>/dev/null | grep -oE 'content-desc="Chapter[^"]*"[^>]*bounds="[^"]*"' | grep -oE '[0-9]+' | tail -4 | tr '\n' ' ')"
  read -r x1 y1 x2 y2 <<<"$at"
  if [[ -n "${y2:-}" ]]; then
    adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
    sleep 2
    break
  fi
done
shot 17-chapters

# Search: the field takes focus on open; type a query and submit.
open_screen --es screen search
sleep 3
adb shell input text "ambient"
adb shell input keyevent 66
sleep 4
shot 10-search

capture 11-home-light 6 --es screen home --es theme light --es palette CITRUS
capture 12-now-playing-light 10 --es screen player --es theme light --es palette COBALT
capture 13-settings-rose 8 --es screen settings --es palette ROSE

# A few seconds of the visualizer moving.
open_screen --es screen player
sleep 6
adb shell screenrecord --time-limit 8 --bit-rate 6000000 /sdcard/player.mp4 || true
adb pull /sdcard/player.mp4 "$OUT/14-now-playing.mp4" >/dev/null 2>&1 || true

capture 15-dither-player 10 --es screen player --ez dither true
capture 16-dither-home 6 --es screen home --es theme light --ez dither true

ls -l "$OUT"
