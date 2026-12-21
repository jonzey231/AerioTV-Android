#!/usr/bin/env python3
"""Device benchmark results against stored baselines. See docs/Performance.md ("Device benchmarks").

The benchmark module (benchmark/) writes Macrobenchmark JSON. This script turns it into the
numbers we hold the app to and compares them with perf/baselines/device/<device>.json, one file
per device kind (the CI emulators tv_api34 and phone_api34; a local device gets its own name and
is only ever compared with itself).

  compare <device> <results.json...>   fail on a regression (exit 1), print a table
  record  <device> <results.json...>   write the baseline; keeps the lower (better) of old and new
                                       for every number unless --allow-slower
  diff    <before.json> <after.json>   a before/after table for a PR, no baseline needed

A number is a regression when it is more than TOLERANCE worse than its baseline AND worse by more
than its noise floor (an emulator's frame times wander by a millisecond or two; a start-up by tens).
Record from several runs of the same build, one file each: the baseline then also holds how far
identical runs differ, and compare allows for that, so it flags changes and not the machine.
A benchmark in the baseline that did not run fails too: a benchmark cannot quietly disappear.
"""
import argparse
import glob
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
BASELINES = os.path.join(HERE, "baselines", "device")
TOLERANCE = 0.20
# Absolute noise floors, by kind of number.
FLOOR_MS = {"frame": 2.0, "span": 40.0, "startup": 60.0}


def kind(metric):
    if metric.startswith("frame"):
        return "frame"
    if metric.startswith("timeTo"):
        return "startup"
    return "span"


def numbers(paths):
    """{benchmark: {number: value}} from Macrobenchmark JSON files (medians; frame percentiles)."""
    out = {}
    for pattern in paths:
        for path in glob.glob(pattern, recursive=True) or [pattern]:
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
            for b in data.get("benchmarks", []):
                name = b["name"].split("[")[0]
                row = out.setdefault(name, {})
                for metric, v in (b.get("metrics") or {}).items():
                    if metric == "frameCount":
                        continue
                    row[metric] = round(float(v["median"]), 2)
                for metric, v in (b.get("sampledMetrics") or {}).items():
                    for p in ("P50", "P90", "P99"):
                        if p in v:
                            row[f"{metric}.{p}"] = round(float(v[p]), 2)
    if not out:
        sys.exit(f"No benchmark results in {paths}")
    return out


def baseline_path(device):
    return os.path.join(BASELINES, f"{device}.json")


def load(device):
    p = baseline_path(device)
    if not os.path.exists(p):
        return None
    with open(p, encoding="utf-8") as f:
        return json.load(f)["benchmarks"]


def spreads(device):
    """{benchmark: {number: how much slower, as a share, the slowest identical run was}}; may be empty."""
    p = baseline_path(device)
    if not os.path.exists(p):
        return {}
    with open(p, encoding="utf-8") as f:
        return json.load(f).get("spread", {})


def verdict(metric, now, base, spread=0.0):
    if base is None:
        return "no baseline"
    worse = now - base
    # Identical runs that differ by more than TOLERANCE cannot show a change smaller than that.
    if worse > base * max(TOLERANCE, spread) and worse > FLOOR_MS[kind(metric)]:
        return f"SLOWER +{worse / base * 100:.0f}%"
    return "ok"


def table(rows, title):
    lines = [f"### {title}", "", "| benchmark | number | baseline | now | |", "|---|---|---:|---:|---|"]
    lines += [f"| {b} | {m} | {'' if base is None else base} | {now} | {v} |" for b, m, base, now, v in rows]
    return "\n".join(lines) + "\n"


def report(text):
    print(text)
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary:
        with open(summary, "a", encoding="utf-8") as f:
            f.write(text + "\n")


def compare(device, paths):
    base = load(device)
    if base is None:
        sys.exit(f"No baseline for {device}: record one with 'record {device} <results>' (docs/Performance.md)")
    now = numbers(paths)
    spread = spreads(device)
    rows, failures = [], []
    for b in sorted(set(base) | set(now)):
        if b not in now:
            failures.append(f"{b}: in the baseline but did not run")
            continue
        for m in sorted(now[b]):
            old = base.get(b, {}).get(m)
            v = verdict(m, now[b][m], old, spread.get(b, {}).get(m, 0.0))
            rows.append((b, m, old, now[b][m], v))
            if v.startswith("SLOWER") or v == "no baseline":
                failures.append(f"{b} {m}: {v} ({old} -> {now[b][m]})")
    report(table(rows, f"Device benchmarks on {device}"))
    if failures:
        print("Regressions (fix the cause; see docs/Performance.md):\n" + "\n".join(failures))
        sys.exit(1)


def record(device, paths, allow_slower):
    old = load(device) or {}
    # Each file is one run of the same build. The baseline is their best; how far the slowest was
    # from it is the spread compare() allows for. One run alone tells nothing about the spread.
    runs = [numbers([p]) for pattern in paths for p in (sorted(glob.glob(pattern, recursive=True)) or [pattern])]
    now, spread = {}, {}
    for run in runs:
        for b, row in run.items():
            for m, v in row.items():
                now.setdefault(b, {})[m] = min(v, now.get(b, {}).get(m, v))
    for b, row in now.items():
        for m, best in row.items():
            slowest = max(run[b][m] for run in runs if m in run.get(b, {}))
            if best > 0 and slowest > best:
                spread.setdefault(b, {})[m] = math.ceil((slowest / best - 1) * 100) / 100
    raised = []
    kept = {}
    for b, row in now.items():
        kept[b] = {}
        for m, v in row.items():
            prev = old.get(b, {}).get(m)
            keep = v if prev is None or allow_slower else min(prev, v)
            if prev is not None and keep > prev:
                raised.append(f"{b} {m}")
            kept[b][m] = keep
    os.makedirs(BASELINES, exist_ok=True)
    with open(baseline_path(device), "w", encoding="utf-8", newline="\n") as f:
        json.dump({"note": "Written by perf/device-bench.py record. Milliseconds; medians, frame percentiles.",
                   "runs": len(runs), "spread": spread, "benchmarks": kept}, f, indent=2, sort_keys=True)
        f.write("\n")
    print(f"Recorded {baseline_path(device)}" + (f"; raised on purpose: {', '.join(raised)}" if raised else ""))


def diff(before, after):
    a, b = numbers([before]), numbers([after])
    rows = [(n, m, a.get(n, {}).get(m), b[n][m], verdict(m, b[n][m], a.get(n, {}).get(m)))
            for n in sorted(b) for m in sorted(b[n])]
    report(table(rows, "Before and after"))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("compare"); c.add_argument("device"); c.add_argument("results", nargs="+")
    r = sub.add_parser("record"); r.add_argument("device"); r.add_argument("results", nargs="+")
    r.add_argument("--allow-slower", action="store_true", help="raise numbers too (say why in the PR)")
    d = sub.add_parser("diff"); d.add_argument("before"); d.add_argument("after")
    a = ap.parse_args()
    if a.cmd == "compare":
        compare(a.device, a.results)
    elif a.cmd == "record":
        record(a.device, a.results, a.allow_slower)
    else:
        diff(a.before, a.after)


if __name__ == "__main__":
    main()
