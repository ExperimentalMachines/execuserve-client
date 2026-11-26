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

# Passes only when every sign of the run agrees it passed (am instrument exits 0 on failing
# tests, so its output is what has to be read): adb exited 0; exactly one final result, and it
# is success; no crash; no test reported an error, a failure, a skip or an ignore; the tests
# that started and the tests that passed are exactly the @Test methods of the class, each
# once; and the summary is "OK (N tests)" for that N, with no FAILURES line.
check_run() {
  python3 - "$1" "$2" "$3" <<'PY'
import re, sys
log_path, class_file, adb_status = sys.argv[1:4]
log = open(log_path, errors="replace").read().splitlines()
expected = re.findall(r"@Test\s+fun\s+(\w+)\s*\(", open(class_file).read())
problems = []
if adb_status != "0":
    problems.append(f"adb exited {adb_status}")
if any(m in line for line in log for m in ("INSTRUMENTATION_FAILED", "Process crashed", "INSTRUMENTATION_RESULT: shortMsg")):
    problems.append("the instrumentation crashed")
finals = [line.split(":", 1)[1].strip() for line in log if line.startswith("INSTRUMENTATION_CODE:")]
if finals != ["-1"]:
    problems.append(f"final results {finals}, expected exactly one success (-1)")
block, started, passed = {}, [], []
for line in log:
    if line.startswith("INSTRUMENTATION_STATUS: "):
        key, _, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
        block[key] = value
    elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
        code = line.split(":", 1)[1].strip()
        test = block.get("test")
        if code in ("-1", "-2", "-3", "-4"):
            problems.append(f"{test or 'a test'} reported status {code}")
        elif code == "1" and test:
            started.append(test)
        elif code == "0" and test:
            passed.append(test)
        block = {}
for name, seen in (("started", started), ("passed", passed)):
    if sorted(seen) != sorted(expected):
        problems.append(f"tests {name}: {sorted(seen)}, expected {sorted(expected)}")
if any("FAILURES!!!" in line for line in log):
    problems.append("the summary reports failures")
summaries = [line for line in log if re.fullmatch(r"OK \(\d+ tests?\)", line)]
if summaries != [f"OK ({len(expected)} test{'s' if len(expected) != 1 else ''})"]:
    problems.append(f"summary {summaries}, expected one 'OK ({len(expected)} tests)'")
if problems:
    print(f"FAILED ({log_path}): " + "; ".join(problems), file=sys.stderr)
    sys.exit(1)
print(f"passed: {len(expected)} of {len(expected)}")
PY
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
