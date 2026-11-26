#!/usr/bin/env bash
# Records the raw phone footage for the showcase video: another app asking ExecuServe to start
# and streaming replies from it, with airplane mode on, then ExecuServe's own request log.
#
#   scripts/showcase/record.sh [--serial S] [--out DIR]
#
# Needs ExecuServe installed with a chat model and the key in test-model/key (as
# scripts/test-on-phone.sh leaves it), and the sample app installed. Writes DIR/raw.mp4 (the
# phone's screen, vertical) and DIR/events.json (when each step happened, in seconds from the
# start of the recording), which scripts/showcase/compose.py turns into the showcase.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
PKG="org.experimentalmachines.execuserve"
SAMPLE="$PKG.sample"
SERIAL=""
OUT="$ROOT/test-model/showcase"
while [ $# -gt 0 ]; do
  case "$1" in
    --serial|-s) SERIAL="${2:?}"; shift ;;
    --out) OUT="${2:?}"; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
mkdir -p "$OUT"
A="adb"
[ -n "$SERIAL" ] && A="adb -s $SERIAL"
KEY=$(cat "$ROOT/test-model/key")

ui_dump() { $A shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; $A shell cat /sdcard/ui.xml; }
# find_ui ATTR VALUE: centre of the first node whose ATTR equals VALUE (or contains it, with ~VALUE).
find_ui() { ui_dump | python3 -c "
import sys, re
x = sys.stdin.read(); attr, val = sys.argv[1], sys.argv[2]
for m in re.finditer(r'<node [^>]*>', x):
    n = m.group(0)
    a = re.search(attr + r'=\"([^\"]*)\"', n)
    if a and (val[1:] in a.group(1) if val.startswith('~') else a.group(1) == val):
        x1, y1, x2, y2 = map(int, re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', n).groups())
        print((x1 + x2) // 2, (y1 + y2) // 2); break
" "$1" "$2"; }
tap_ui() { local xy; xy=$(find_ui "$1" "$2"); [ -n "$xy" ] || { echo "not on screen: $1=$2" >&2; exit 1; }; $A shell input tap $xy; }
wait_ui() { local i; for i in $(seq 1 "${3:-60}"); do [ -n "$(find_ui "$1" "$2")" ] && return 0; sleep 0.5; done; echo "timed out waiting for $1=$2" >&2; exit 1; }

START=0
EVENTS="$OUT/events.json"
mark() { python3 -c "import json,sys,time; p=sys.argv[1]; d=json.load(open(p)); d.append({'t': round(time.time()-float(sys.argv[2]),2), 'event': sys.argv[3]}); json.dump(d, open(p,'w'), indent=1)" "$EVENTS" "$START" "$1"; echo "  $1"; }

echo "Preparing the phone..."
$A shell input keyevent KEYCODE_WAKEUP
$A shell wm dismiss-keyguard >/dev/null 2>&1 || true
$A shell svc power stayon true
$A shell cmd connectivity airplane-mode enable
$A shell am start-foreground-service -n "$PKG/$PKG.app.serve.ServeService" -a "$PKG.action.STOP" >/dev/null
$A shell am force-stop "$SAMPLE"
$A shell input keyevent KEYCODE_HOME
sleep 3

echo "Recording..."
$A shell rm -f /sdcard/showcase.mp4
$A shell "screenrecord --bit-rate 12000000 --time-limit 170 /sdcard/showcase.mp4" &
RECORDER=$!
sleep 1
START=$(python3 -c "import time; print(time.time())")
echo "[]" > "$EVENTS"
mark recording
sleep 2.5

mark open_sample
$A shell am start -n "$SAMPLE/.MainActivity" -e key "$KEY" >/dev/null
wait_ui text "ExecuServe is installed"
sleep 3

mark tap_start
tap_ui content-desc start
wait_ui text "Start ExecuServe?"
mark confirmation_shown
sleep 4
tap_ui text Start
mark confirmed
wait_ui text "~Running:"
mark running
sleep 3

mark ask_short
tap_ui content-desc ask
wait_ui text "~first token" 
mark answered_short
sleep 4

mark type_long
tap_ui content-desc prompt
$A shell input keycombination 113 29   # Ctrl+A
$A shell input keyevent KEYCODE_DEL
$A shell input text "Write%sa%sshort%sstory,%sabout%s120%swords,%sabout%sa%srobot%swho%slearns%sto%spaint."
sleep 1.5
$A shell input keyevent KEYCODE_BACK   # hide the keyboard
sleep 1.5
mark ask_long
tap_ui content-desc ask
wait_ui text "~first token" 80
mark answered_long
sleep 5

mark open_execuserve
$A shell am start -n "$PKG/.app.ui.MainActivity" >/dev/null
sleep 2
tap_ui text Requests
mark requests_shown
sleep 6

mark end
$A shell pkill -INT screenrecord || true
wait "$RECORDER" 2>/dev/null || true
sleep 2
$A pull /sdcard/showcase.mp4 "$OUT/raw.mp4" >/dev/null
$A shell cmd connectivity airplane-mode disable
echo "Footage: $OUT/raw.mp4, steps: $EVENTS"
