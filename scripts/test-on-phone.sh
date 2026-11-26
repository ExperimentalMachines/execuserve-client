#!/usr/bin/env bash
# Runs the client's on-phone tests against ExecuServe on a connected phone.
#
#   scripts/test-on-phone.sh --model path/to/Qwen3-0.6B-8da4w-2k.pte [--serial S] [--execuserve app-release.apk]
#
# What it does, in order: installs ExecuServe if an APK is given, pushes the model beside its
# tokenizer, starts the server with a key made here (by the same shell-only intent as
# ExecuServe's own CLI), installs the sample and its tests, runs them, then stops the server
# and runs the start-confirmation test, which needs it stopped.
#
# Everything goes through adb on the phone, so it works when adb reaches a phone in a device
# cloud through a tunnel (set ANDROID_ADB_SERVER_PORT to the tunnel's local port); nothing is
# forwarded to this machine.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PKG="org.experimentalmachines.execuserve"
SERVICE="$PKG.app.serve.ServeService"
RUNNER="$PKG.sample.test/androidx.test.runner.AndroidJUnitRunner"
PORT=8080
SERIAL=""
MODEL=""
EXECUSERVE_APK=""

while [ $# -gt 0 ]; do
  case "$1" in
    --model) MODEL="${2:?}"; shift ;;
    --serial|-s) SERIAL="${2:?}"; shift ;;
    --execuserve) EXECUSERVE_APK="${2:?}"; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
[ -n "$MODEL" ] || { echo "--model is required" >&2; exit 2; }

ADB=(adb)
[ -n "$SERIAL" ] && ADB+=(-s "$SERIAL")
"${ADB[@]}" get-serialno >/dev/null

KEY_FILE="$ROOT/test-model/key"
if [ ! -f "$KEY_FILE" ]; then
  mkdir -p "$(dirname "$KEY_FILE")"
  (umask 077; printf 'es-adb-%s' "$(openssl rand -hex 20)" > "$KEY_FILE")
fi
KEY=$(cat "$KEY_FILE")

if [ -n "$EXECUSERVE_APK" ]; then
  echo "Installing ExecuServe..."
  "${ADB[@]}" install -r "$EXECUSERVE_APK" >/dev/null
fi

STEM=$(basename "$MODEL" .pte)
TOKENIZER="$(dirname "$MODEL")/tokenizer.json"
[ -f "$TOKENIZER" ] || TOKENIZER="$(dirname "$MODEL")/../tokenizer.json"
[ -f "$TOKENIZER" ] || { echo "no tokenizer.json beside $MODEL" >&2; exit 2; }
ID=$(echo "$STEM" | tr '[:upper:]' '[:lower:]' | sed 's/[^a-z0-9._-]/-/g')
REMOTE="/sdcard/Android/data/$PKG/files/models"

"${ADB[@]}" shell am start-foreground-service -n "$PKG/$SERVICE" -a "$PKG.action.KEEP_ALIVE" >/dev/null
for _ in $(seq 1 20); do "${ADB[@]}" shell "[ -d $REMOTE ]" && break; sleep 0.5; done
echo "Pushing $STEM..."
"${ADB[@]}" push "$MODEL" "$REMOTE/$ID.pte" >/dev/null
"${ADB[@]}" push "$TOKENIZER" "$REMOTE/$ID.tokenizer.json" >/dev/null

echo "Starting ExecuServe with $ID..."
"${ADB[@]}" shell am start-foreground-service -n "$PKG/$SERVICE" -a "$PKG.action.START" \
  --es model "$ID" --ei port "$PORT" --es bind loopback --es key "$KEY" --ei threads -1 >/dev/null
for _ in $(seq 1 60); do "${ADB[@]}" shell "curl -fsS -m 2 http://127.0.0.1:$PORT/health" >/dev/null 2>&1 && break; sleep 1; done
"${ADB[@]}" shell "curl -fsS -m 300 -X POST -H 'Authorization: Bearer $KEY' http://127.0.0.1:$PORT/v1/execuserve/models/$ID/load" >/dev/null

echo "Building and installing the sample and its tests..."
(cd "$ROOT" && ./gradlew -q :client:testDebugUnitTest :sample:assembleDebug :sample:assembleDebugAndroidTest)
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/debug/sample-debug.apk" >/dev/null
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/androidTest/debug/sample-debug-androidTest.apk" >/dev/null
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP
"${ADB[@]}" shell svc power stayon true

echo "Running the client tests against the server..."
"${ADB[@]}" shell am instrument -w -r -e class "$PKG.sample.ExecuServeOnPhoneTest" -e execuserveKey "$KEY" -e execuserveModel "$ID" "$RUNNER" \
  | tee /tmp/execuserve-client-tests.txt | grep -E '^\[ExecuServeClientTest\]|^OK|^FAILURES|^Tests run'

echo "Stopping ExecuServe and running the start-confirmation test..."
"${ADB[@]}" shell am start-foreground-service -n "$PKG/$SERVICE" -a "$PKG.action.STOP" >/dev/null
sleep 3
"${ADB[@]}" shell am instrument -w -r -e class "$PKG.sample.StartFlowTest" -e startFlow true "$RUNNER" \
  | tee /tmp/execuserve-client-start.txt | grep -E '^OK|^FAILURES|^Tests run'
