#!/usr/bin/env python3
"""Summarises a bench-on-phone.sh run: summarize_bench.py DIR (reads bench.jsonl, curl-status-seconds.txt)."""
import json
import statistics
import sys
from pathlib import Path

run = Path(sys.argv[1])
rows = [json.loads(line) for line in (run / "bench.jsonl").read_text().splitlines() if line.strip()]
curl_ms = [float(x) * 1000 for x in (run / "curl-status-seconds.txt").read_text().split()]


def spread(values, digits=0):
    """median [min to max], n"""
    values = [v for v in values if v is not None]
    if not values:
        return "n/a"
    fmt = f"{{:.{digits}f}}"
    return f"{fmt.format(statistics.median(values))} [{fmt.format(min(values))} to {fmt.format(max(values))}]"


def col(group, name):
    return [r.get(name) for r in group]


out = []
out.append("| Measure | Median [min to max] | n |")
out.append("|---|---|---|")
status = [r for r in rows if r["kind"] == "status_round_trip"]
out.append(f"| Status round trip, phone's curl (ms) | {spread(curl_ms, 1)} | {len(curl_ms)} |")
out.append(f"| Status round trip, through the library (ms) | {spread(col(status, 'client_total_ms'))} | {len(status)} |")
load = [r for r in rows if r["kind"] == "load"]
out.append(f"| Loading the model into memory (ms) | {spread(col(load, 'client_total_ms'))} | {len(load)} |")
out.append("")

fresh = [r for r in rows if r["kind"] == "fresh"]
sizes = sorted({r["size_words"] for r in fresh})
out.append("Fresh prompts (nothing cached), streamed, greedy, thinking off:")
out.append("")
out.append("| Prompt tokens | Reply tokens | First token, app (ms) | First token, server (ms) | Prefill (tok/s) | Decode (tok/s) | Whole reply, app (ms) | App-side overhead (ms) | Cached | Thermal status | Cooling wait (s) | Retries | n |")
out.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|")
for size in sizes:
    g = [r for r in fresh if r["size_words"] == size]
    out.append(
        f"| {spread(col(g, 'prompt_tokens'))} | {spread(col(g, 'completion_tokens'))} | {spread(col(g, 'client_first_token_ms'))} "
        f"| {spread(col(g, 'server_first_token_ms'))} | {spread(col(g, 'prefill_tokens_per_s'), 1)} | {spread(col(g, 'decode_tokens_per_s'), 1)} "
        f"| {spread(col(g, 'client_total_ms'))} | {spread(col(g, 'client_overhead_ms'))} | {spread(col(g, 'cached_tokens'))} "
        f"| {sorted(set(col(g, 'thermal_status')))} | {spread([(v or 0) / 1000 for v in col(g, 'cool_wait_ms')])} | {sum(col(g, 'retries')) if all(x is not None for x in col(g, 'retries')) else 'n/a'} | {len(g)} |"
    )
out.append("")

first = [r for r in rows if r["kind"] == "followup_first_turn"]
second = [r for r in rows if r["kind"] == "followup_second_turn"]
if first and second:
    out.append("A follow-up to a long first turn whose reply ended on its own (the second turn extends the first):")
    out.append("")
    out.append("| Turn | Prompt tokens | Cached | New tokens read | First token, app (ms) | Whole reply, app (ms) | Replies | n |")
    out.append("|---|---|---|---|---|---|---|---|")
    for label, g in (("first", first), ("second", second)):
        new = [(r.get("prompt_tokens") or 0) - (r.get("cached_tokens") or 0) for r in g]
        out.append(
            f"| {label} | {spread(col(g, 'prompt_tokens'))} | {spread(col(g, 'cached_tokens'))} | {spread(new)} "
            f"| {spread(col(g, 'client_first_token_ms'))} | {spread(col(g, 'client_total_ms'))} | {', '.join(sorted(set(str(r.get('reply')) for r in g)))} | {len(g)} |"
        )
    out.append("")

finishes = sorted({r.get("finish") for r in rows if r.get("finish")})
out.append(f"Finish reasons seen: {', '.join(finishes)}. Thermal status: 0 none, 1 light, 2 moderate, 3 severe.")
print("\n".join(out))
