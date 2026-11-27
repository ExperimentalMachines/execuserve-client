#!/usr/bin/env python3
"""Run the installed Local Chat UI test without putting a key in source or console output."""
import argparse
from pathlib import Path
import re
import subprocess
import sys

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--serial", required=True)
parser.add_argument("--key-file", type=Path, required=True)
parser.add_argument("--out", type=Path)
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
out = (args.out or root / "test-model/local-chat-ui").resolve()
out.mkdir(parents=True, exist_ok=True)
key = args.key_file.read_text().strip()
if not re.fullmatch(r"[A-Za-z0-9_.=-]+", key):
    parser.error("Expected a nonempty ExecuServe API key")
adb = ["adb", "-s", args.serial]
# Start from a first launch: no saved key, model or settings.
subprocess.run(adb + ["shell", "pm", "clear", "org.experimentalmachines.execuserve.demo"], check=True, capture_output=True)
test_class = "org.experimentalmachines.execuserve.demo.PublishedAppTest"
command = adb + [
    "shell", "am", "instrument", "-w", "-r", "-e", "class", test_class,
    "-e", "execuserveKey", key,
    "org.experimentalmachines.execuserve.demo.test/androidx.test.runner.AndroidJUnitRunner",
]
try:
    result = subprocess.run(command, capture_output=True, text=True, timeout=900)
    output, exit_code = result.stdout + result.stderr, result.returncode
except subprocess.TimeoutExpired as error:
    # TimeoutExpired's default traceback includes the command (and therefore the key).
    def decoded(value):
        return value.decode(errors="replace") if isinstance(value, bytes) else value or ""
    output = decoded(error.stdout) + decoded(error.stderr) + "\nUI test timed out after 900 seconds.\n"
    exit_code = 124
log = out / "instrumentation.txt"
log.write_text(output.replace(key, "[REDACTED]"))
print(log.read_text(), end="")
validation = subprocess.run([
    sys.executable, str(root / "scripts/check_run.py"), str(log),
    str(Path(__file__).parent / "src/androidTest/kotlin/org/experimentalmachines/execuserve/demo/PublishedAppTest.kt"),
    str(exit_code),
])
subprocess.run(adb + [
    "pull", "/sdcard/Android/data/org.experimentalmachines.execuserve.demo/files/verification",
    str(out / "screenshots"),
], capture_output=True)
print("Evidence:", out)
sys.exit(validation.returncode)
