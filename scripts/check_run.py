#!/usr/bin/env python3
"""Whether one `am instrument -r` run passed: check_run.py LOG TEST_CLASS_FILE ADB_EXIT_STATUS.

Passes only when every sign of the run agrees it passed (am instrument exits 0 on failing
tests, so its output is what has to be read): adb exited 0; exactly one final result, and it
is success; no crash; no test reported an error, a failure, a skip or an ignore; the tests
that started and the tests that passed are exactly the @Test methods of the class, each once;
and the summary is "OK (N tests)" for that N, with no FAILURES line.
"""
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
