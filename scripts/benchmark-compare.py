#!/usr/bin/env python3
"""Compare JMH results of two builds of the library, or summarize one.

    benchmark-compare.py compare --base BASE.json... --head HEAD.json...
    benchmark-compare.py summarize RESULT.json... [--aar FILE] [--commit SHA]

The inputs are the JSON files `./gradlew :benchmarks:jmh` writes (run with
`-prof gc`), or summaries written by `summarize`. Several files on one side
are pooled: scripts/benchmark-ab.sh alternates base and head runs so that
drift in the machine's speed lands on both sides.

`compare` prints a Markdown table and exits 1 when allocations regressed.

Allocations per call (gc.alloc.rate.norm) are close to deterministic, so they
are a gate: a benchmark fails when every head fork allocated more than every
base fork, by more than the slack: ALLOCATION_SLACK bytes per call or
ALLOCATION_SLACK_RATIO of the base, whichever is larger. Comparing the ranges
rather than the means keeps the gate tight for the benchmarks that are
deterministic and tolerant for the few that are not (file rollover, exception
rendering, configuration), where the JIT and timing move the figure a little
from fork to fork.

Time per call is noisy, so it is reported, never a failure: a benchmark is
marked slower when the difference exceeds both TIME_THRESHOLD and the
statistical error of the two means. With --allocations-only (for comparing
against a result from another machine or day) times are left out.
"""

import argparse
import json
import math
import os
import sys

ALLOCATION_SLACK = 0.5  # bytes per call
ALLOCATION_SLACK_RATIO = 0.0025  # of the base; a boxed int on a 1.5 kB log call is 1%
TIME_THRESHOLD = 0.05  # fraction of the base time
Z_999 = 3.29  # two-sided 99.9% quantile of the normal distribution
PREFIX = "com.github.tony19.logback.benchmarks."


def mean(values):
    return sum(values) / len(values)


def std_error(values):
    if len(values) < 2:
        return 0.0
    m = mean(values)
    return math.sqrt(sum((v - m) ** 2 for v in values) / (len(values) - 1) / len(values))


def load(paths):
    """Returns {benchmark: {"unit", "times": [per iteration], "allocations": [per fork]}}."""
    pooled = {}
    for path in paths:
        with open(path) as f:
            data = json.load(f)
        if isinstance(data, dict):  # a summary written by `summarize`
            for name, entry in data["benchmarks"].items():
                into = pooled.setdefault(name, {"unit": entry["unit"], "times": [], "allocations": []})
                into["times"] += entry["times"]
                into["allocations"] += entry["allocations"]
            continue
        for result in data:
            name = result["benchmark"]
            if name.startswith(PREFIX):
                name = name[len(PREFIX):]
            primary = result["primaryMetric"]
            into = pooled.setdefault(name, {"unit": primary["scoreUnit"], "times": [], "allocations": []})
            for fork in primary["rawData"]:
                into["times"] += fork
            allocation = result.get("secondaryMetrics", {}).get("gc.alloc.rate.norm")
            if allocation is None:
                sys.exit(f"{path}: {name} has no gc.alloc.rate.norm; run JMH with -prof gc")
            into["allocations"] += [mean(fork) for fork in allocation["rawData"]]
    return pooled


def number(value):
    if value >= 100:
        return f"{value:,.0f}"
    if value >= 10:
        return f"{value:.1f}"
    return f"{value:.2f}"


def percent(base, head):
    if base < 0.01:  # JMH reports a call that allocates nothing as ~1e-5 B/op
        return "0%" if head < 0.01 else "new"
    return f"{(head - base) / base * 100:+.1f}%"


def compare(args):
    base = load(args.base)
    head = load(args.head)
    failures = []
    slower = []

    header = ["Benchmark", "B/op base", "B/op head", "Δ"]
    if not args.allocations_only:
        header += ["ns/op base", "ns/op head", "Δ"]
    rows = []
    for name in sorted(set(base) | set(head)):
        if name not in base or name not in head:
            rows.append([name, "only in " + ("head" if name in head else "base")] + [""] * (len(header) - 2))
            continue
        b, h = base[name], head[name]
        b_alloc, h_alloc = mean(b["allocations"]), mean(h["allocations"])
        alloc_delta = percent(b_alloc, h_alloc)
        slack = max(ALLOCATION_SLACK, ALLOCATION_SLACK_RATIO * b_alloc)
        if min(h["allocations"]) > max(b["allocations"]) + slack:
            failures.append(name)
            alloc_delta += " ❌"
        row = [name, number(b_alloc), number(h_alloc), alloc_delta]
        if not args.allocations_only:
            b_time, h_time = mean(b["times"]), mean(h["times"])
            error = Z_999 * math.hypot(std_error(b["times"]), std_error(h["times"]))
            time_delta = percent(b_time, h_time)
            if h_time - b_time > max(TIME_THRESHOLD * b_time, error):
                slower.append(name)
                time_delta += " ⚠️"
            row += [number(b_time), number(h_time), time_delta]
        rows.append(row)

    print("| " + " | ".join(header) + " |")
    print("|---|" + "---:|" * (len(header) - 1))
    for row in rows:
        print("| " + " | ".join(row) + " |")
    print()
    if failures:
        print(f"❌ Allocations per call grew in: {', '.join(failures)}.")
    else:
        print("✅ No benchmark allocates more per call than the base.")
    if slower:
        print(f"⚠️ Slower by more than {TIME_THRESHOLD:.0%} and the measurement error: {', '.join(slower)}. "
              "Explain or fix before merging.")
    return 1 if failures else 0


def summarize(args):
    results = load(args.results)
    with open(args.results[0]) as f:
        first = json.load(f)[0]
    summary = {
        "commit": args.commit,
        "jdk": f"{first['vmName']} {first['jdkVersion']}",
        "jmh": first["jmhVersion"],
        "cpus": os.cpu_count(),
        "benchmarks": {
            name: {
                "unit": entry["unit"],
                "time": round(mean(entry["times"]), 3),
                "allocation": round(mean(entry["allocations"]), 3),
                "times": [round(v, 3) for v in entry["times"]],
                "allocations": [round(v, 3) for v in entry["allocations"]],
            }
            for name, entry in sorted(results.items())
        },
    }
    if args.aar:
        summary["aarBytes"] = os.path.getsize(args.aar)
    json.dump(summary, sys.stdout, indent=2)
    print()
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)

    c = commands.add_parser("compare")
    c.add_argument("--base", nargs="+", required=True)
    c.add_argument("--head", nargs="+", required=True)
    c.add_argument("--allocations-only", action="store_true")
    c.set_defaults(run=compare)

    s = commands.add_parser("summarize")
    s.add_argument("results", nargs="+")
    s.add_argument("--aar")
    s.add_argument("--commit")
    s.set_defaults(run=summarize)

    args = parser.parse_args()
    sys.exit(args.run(args))


if __name__ == "__main__":
    main()
