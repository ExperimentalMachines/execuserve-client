#!/usr/bin/env bash
# Measures inference speed and latency as an app sees them, through this library, against
# ExecuServe already serving a model on a connected phone (scripts/test-on-phone.sh leaves it so).
#
#   scripts/bench-on-phone.sh --model <id> [--serial S] [--runs 5] [--max-tokens 256] [--out DIR]
#
# Records the phone (chip, clocks, thermal state, battery), times status round trips with the
# phone's own curl as an HTTP floor, runs the LatencyBenchmark instrumented test (fresh prompts
# of three sizes, a cold load, a cached follow-up), pulls its JSON lines and writes summary.md.
# Through a device-cloud tunnel, set ANDROID_ADB_SERVER_PORT to the tunnel's local port.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PKG="org.experimentalmachines.execuserve"
SAMPLE="$PKG.sample"
RUNNER="$SAMPLE.test/androidx.test.runner.AndroidJUnitRunner"
PORT=8080
SERIAL=""
MODEL=""
RUNS=5
MAX_TOKENS=256
OUT=""

while [ $# -gt 0 ]; do
  case "$1" in
    --model) MODEL="${2:?}"; shift ;;
    --serial|-s) SERIAL="${2:?}"; shift ;;
    --runs) RUNS="${2:?}"; shift ;;
    --max-tokens) MAX_TOKENS="${2:?}"; shift ;;
    --out) OUT="${2:?}"; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
[ -n "$MODEL" ] || { echo "--model is required (the id ExecuServe serves it as)" >&2; exit 2; }
[ -n "$OUT" ] || OUT="$ROOT/test-model/bench/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$OUT"

ADB=(adb)
[ -n "$SERIAL" ] && ADB+=(-s "$SERIAL")
KEY=$(cat "$ROOT/test-model/key")
[[ "$KEY" =~ ^[A-Za-z0-9._-]{16,}$ ]] || { echo "unexpected key format in test-model/key" >&2; exit 2; }

phone_state() {
  "${ADB[@]}" shell '
    echo "time_utc $(date -u +%Y-%m-%dT%H:%M:%SZ)"
    dumpsys thermalservice | grep -m1 "Thermal Status"
    dumpsys battery | grep -E "AC powered|level|temperature"
    for c in /sys/devices/system/cpu/cpufreq/policy*; do echo "$c cpus=$(cat $c/related_cpus | tr " " ,) max=$(cat $c/cpuinfo_max_freq) allowed_max=$(cat $c/scaling_max_freq) gov=$(cat $c/scaling_governor)"; done'
}

echo "Recording the phone..."
{
  "${ADB[@]}" shell 'echo "soc $(getprop ro.soc.manufacturer) $(getprop ro.soc.model)"; echo "model $(getprop ro.product.model)"; echo "android $(getprop ro.build.version.release) sdk $(getprop ro.build.version.sdk)"; echo "fingerprint $(getprop ro.build.fingerprint)"; grep MemTotal /proc/meminfo'
  "${ADB[@]}" shell "dumpsys package $PKG | grep -m2 -E 'versionName|versionCode'"
  echo "--- before"
  phone_state
} > "$OUT/device.txt"

"${ADB[@]}" shell "curl -fsS -m 3 http://127.0.0.1:$PORT/health" >/dev/null || { echo "ExecuServe is not answering on the phone" >&2; exit 1; }

echo "Timing status round trips with the phone's curl..."
"${ADB[@]}" shell "for i in \$(seq 1 20); do curl -s -o /dev/null -w '%{time_total}\n' -H 'Authorization: Bearer $KEY' http://127.0.0.1:$PORT/v1/execuserve/status; done" > "$OUT/curl-status-seconds.txt"

echo "Building and installing the sample and its tests..."
(cd "$ROOT" && ./gradlew -q :sample:assembleDebug :sample:assembleDebugAndroidTest)
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/debug/sample-debug.apk" >/dev/null
"${ADB[@]}" install -r -t "$ROOT/sample/build/outputs/apk/androidTest/debug/sample-debug-androidTest.apk" >/dev/null

echo "Running the benchmark ($RUNS runs per size, up to $MAX_TOKENS tokens per reply)..."
status=0
"${ADB[@]}" shell am instrument -w -r -e class "$SAMPLE.LatencyBenchmark" -e bench true \
  -e execuserveKey "$KEY" -e execuserveModel "$MODEL" -e benchRuns "$RUNS" -e benchMaxTokens "$MAX_TOKENS" "$RUNNER" \
  > "$OUT/instrumentation.txt" 2>&1 || status=$?
python3 "$ROOT/scripts/check_run.py" "$OUT/instrumentation.txt" \
  "$ROOT/sample/src/androidTest/kotlin/org/experimentalmachines/execuserve/sample/LatencyBenchmark.kt" "$status"

{ echo "--- after"; phone_state; } >> "$OUT/device.txt"
"${ADB[@]}" pull "/sdcard/Android/data/$SAMPLE/files/bench.jsonl" "$OUT/bench.jsonl" >/dev/null
if grep -qF "$KEY" "$OUT"/*; then echo "warning: the key appears in $OUT" >&2; fi

python3 "$ROOT/scripts/summarize_bench.py" "$OUT" > "$OUT/summary.md"
cat "$OUT/summary.md"
echo "Raw data and summary: $OUT"
