# Baseline

`jdk11.json` and `jdk8.json` summarize a full run of the benchmarks against each artifact,
taken before the Kotlin migration of the core: the library's core and classic packages are
still Java, and only the Android layer is Kotlin.

Each file records the commit, the JDK, the JMH version, the CPU count and the AAR's size, and
for each benchmark the mean time and allocation per call with the samples behind them (times
per iteration, allocations per fork).

- Run in a 4-CPU cloud container (Intel Xeon, 2.1 GHz), OpenJDK 21, JMH 1.37, 3 forks of 5
  one-second iterations after 5 of warm-up.
- **Allocations** are comparable with a run anywhere on the same JDK major version.
- **Times** are not: the machine was shared, and fork-to-fork spread was around ±15%. They
  show the order of magnitude and nothing finer. To judge a change's speed, measure both sides
  on one machine with `scripts/benchmark-ab.sh`.

How to regenerate the files, and when that is legitimate, is in the
[benchmarks README](../README.md#the-committed-baseline).
