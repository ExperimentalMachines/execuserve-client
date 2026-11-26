#!/usr/bin/env bash
# Runs the client's on-phone tests against ExecuServe on a connected phone.
#
#   scripts/test-on-phone.sh --model path/to/Qwen3-0.6B-8da4w-2k.pte [--serial S] [--execuserve app-release.apk] [--out DIR]
#
# The model must be a chat model that can reason (Qwen3 or SmolLM3): the tests ask it for
# thinking and for a few well-known facts.
#
# What it does, in order: installs ExecuServe if an APK is given, pushes the model beside its
# tokenizer, starts the server with a key made here (by the same shell-only intent as
# ExecuServe's own CLI), installs the sample and its tests, runs them, then stops the server
# and runs the start-confirmation test, which needs it stopped. Each run's full instrumentation
# output is kept in --out (default test-model/runs/<UTC time>). It exits non-zero unless every
# test ran and passed: a failure, a crash, a skipped test or a missing count all fail it.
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
OUT=""

while [ $# -gt 0 ]; do
  case "$1" in
    --model) MODEL="${2:?}"; shift ;;
    --serial|-s) SERIAL="${2:?}"; shift ;;
    --execuserve) EXECUSERVE_APK="${2:?}"; shift ;;
    --out) OUT="${2:?}"; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
[ -n "$MODEL" ] || { echo "--model is required" >&2; exit 2; }
[ -n "$OUT" ] || OUT="$ROOT/test-model/runs/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"
TESTS="$ROOT/sample/src/androidTest/kotlin/org/experimentalmachines/execuserve/sample"

# One HTTP request from the phone to ExecuServe on its loopback, with the phone's own toybox
# nc: Android 12 images have no curl, and through a device-cloud tunnel nothing here can
# reach the phone's port. Prints the whole response.
# Connection timeout 3 s; [idle] seconds without data ends it (default 5; loading a model needs more).
phone_http() {
  local method="$1" path="$2" key="${3:-}" idle="${4:-5}" auth=""
  [ -n "$key" ] && auth="Authorization: Bearer $key\r\n"
  "${ADB[@]}" shell "printf '$method $path HTTP/1.0\r\nHost: 127.0.0.1\r\n${auth}Content-Length: 0\r\n\r\n' | nc -w 3 -W $idle 127.0.0.1 $PORT" 2>/dev/null
}
server_up() { phone_http GET /health | grep -q '"status":"ok"'; }

# Passes only when every sign of the run agrees it passed: adb itself succeeded, the runner's
# final result is success, its summary is "OK (N tests)" for exactly the @Test methods in the
# class, and no test reported an error, a failure, a skip or an ignore. (am instrument exits 0
# on failing tests, so its output is what has to be read.)
check_run() {
  local log="$1" class_file="$2" adb_status="$3" expected
  expected=$(grep -c '@Test' "$class_file")
  local why=""
  [ "$adb_status" = 0 ] || why="adb exited $adb_status"
  grep -qE 'INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_RESULT: shortMsg' "$log" && why="the instrumentation crashed"
  grep -qx 'INSTRUMENTATION_CODE: -1' "$log" || why="${why:-no successful final INSTRUMENTATION_CODE}"
  grep -qE 'INSTRUMENTATION_STATUS_CODE: -(1|2)$' "$log" && why="a test failed or errored"
  grep -qE 'INSTRUMENTATION_STATUS_CODE: -(3|4)$' "$log" && why="a test was skipped or ignored"
  grep -q 'FAILURES!!!' "$log" && why="the summary reports failures"
  grep -qxE "OK \($expected tests?\)" "$log" || why="${why:-the summary is not 'OK ($expected tests)'}"
  local finished
  finished=$(grep -c 'INSTRUMENTATION_STATUS_CODE: 0$' "$log" || true)
  [ "$finished" = "$expected" ] || why="${why:-$finished tests passed, expected $expected}"
  if [ -n "$why" ]; then
    echo "FAILED: $why (see $log)" >&2
    grep -E '^(OK|FAILURES|Tests run)' "$log" >&2 || true
    return 1
  fi
  echo "passed: $expected of $expected"
}

ADB=(adb)
[ -n "$SERIAL" ] && ADB+=(-s "$SERIAL")
"${ADB[@]}" get-serialno >/dev/null

KEY_FILE="$ROOT/test-model/key"
if [ ! -f "$KEY_FILE" ]; then
  mkdir -p "$(dirname "$KEY_FILE")"
  (umask 077; printf 'es-adb-%s' "$(openssl rand -hex 20)" > "$KEY_FILE")
fi
KEY=$(cat "$KEY_FILE")
# The key goes into device shell commands: only characters that need no quoting there.
[[ "$KEY" =~ ^[A-Za-z0-9._-]{16,}$ ]] || { echo "the key in $KEY_FILE must be 16+ characters of A-Z a-z 0-9 . _ -" >&2; exit 2; }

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
for _ in $(seq 1 60); do server_up && break; sleep 1; done
server_up || { echo "ExecuServe did not come up; open it on the phone to see why" >&2; exit 1; }
phone_http POST "/v1/execuserve/models/$ID/load" "$KEY" 300 | head -1 | grep -q ' 200 ' \
  || { echo "ExecuServe could not load $ID" >&2; exit 1; }

echo "Building and installing the sample and its tests..."
(cd "$ROOT" && ./gradlew -q :client:testDebugUnitTest :sample:assembleDebug :sample:assembleDebugAndroidTest)
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/debug/sample-debug.apk" >/dev/null
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/androidTest/debug/sample-debug-androidTest.apk" >/dev/null
"${ADB[@]}" shell input keyevent KEYCODE_WAKEUP
"${ADB[@]}" shell wm dismiss-keyguard >/dev/null 2>&1 || true
"${ADB[@]}" shell svc power stayon true

echo "Running the client tests against the server..."
status=0
"${ADB[@]}" shell am instrument -w -r -e class "$PKG.sample.ExecuServeOnPhoneTest" -e execuserveKey "$KEY" -e execuserveModel "$ID" "$RUNNER" \
  > "$OUT/client-tests.txt" 2>&1 || status=$?
grep -E '^\[ExecuServeClientTest\]' "$OUT/client-tests.txt" || true
check_run "$OUT/client-tests.txt" "$TESTS/ExecuServeOnPhoneTest.kt" "$status"

echo "Stopping ExecuServe and running the start-confirmation test..."
"${ADB[@]}" shell am start-foreground-service -n "$PKG/$SERVICE" -a "$PKG.action.STOP" >/dev/null
for _ in $(seq 1 20); do server_up || break; sleep 0.5; done
server_up && { echo "ExecuServe did not stop" >&2; exit 1; }
status=0
"${ADB[@]}" shell am instrument -w -r -e class "$PKG.sample.StartFlowTest" -e startFlow true "$RUNNER" \
  > "$OUT/start-flow.txt" 2>&1 || status=$?
check_run "$OUT/start-flow.txt" "$TESTS/StartFlowTest.kt" "$status"

# The logs carry no key, but make sure before anyone shares them.
if grep -qF "$KEY" "$OUT"/*.txt; then echo "warning: the key appears in $OUT; do not share it" >&2; fi
echo "All on-phone tests passed. Logs: $OUT"
