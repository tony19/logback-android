# Benchmarks

[JMH](https://github.com/openjdk/jmh) benchmarks of the library's hot paths. They exist so that
a change to the library — the Kotlin migration of the core in particular — is measured against
the code it replaces instead of assumed to cost nothing.

They run on the host JVM, against `classes.jar` from a built AAR: the bytecode that is
published, at each artifact's class-file level. Nothing here is published.

## What is measured

| Benchmark | What one call does | Guards |
|---|---|---|
| `LogCallBenchmark.disabledLevel`, `disabledLevelTwoArgs` | `logger.debug(...)` below the logger's level | the level check: most calls in a release build |
| `LogCallBenchmark.enabled`, `enabledNoArgs` | `logger.info(...)` through `%d [%thread] %-5level %logger{36} - %msg%n`, bytes discarded | event creation, pattern converters, encoder |
| `LogCallBenchmark.enabledWithThrowable` | the same with an exception | `ThrowableProxy`, stack-trace rendering |
| `LogCallBenchmark.enabledWithMdcAndMarker` | the same with `%X{...}` and `%marker` | MDC, markers |
| `LogCallBenchmark.enabledWithCallerData` | the same with `%class.%method:%line` | caller-data stack walk |
| `AsyncAppenderBenchmark.enqueue` | handing an event to a non-blocking `AsyncAppender` | `AsyncAppenderBase`, on the calling thread |
| `GetLoggerBenchmark.cached` | `getLogger` for a logger that exists | the logger cache |
| `GetLoggerBenchmark.newContextWith200Loggers` | a new `LoggerContext` and its first 200 loggers | building the logger tree |
| `ConfigurationBenchmark.configure` | configuring from [`benchmark-logback.xml`](src/main/resources/benchmark-logback.xml) | Joran: parse, rules, bean reflection — **app startup** |
| `RollingFileBenchmark.write` | `logger.info(...)` to a `RollingFileAppender` with a size-and-time policy | the file path, including rollovers |

Two numbers come out of each: **time per call** (ns/op) and **bytes allocated per call**
(`gc.alloc.rate.norm`, from JMH's GC profiler).

Each benchmark checks its own setup before it is measured (the rendered line contains the MDC
value, the configuration produced no warning, and so on), and the run fails if a check does. A
benchmark that silently stopped exercising the library would otherwise report an improvement.

## Running them

```bash
./gradlew :benchmarks:jmh                  # the jdk11 artifact
./gradlew :benchmarks:jmh -Pflavor=jdk8    # the jdk8 artifact
./gradlew :benchmarks:jmh -PjmhArgs="LogCallBenchmark -f 1"   # any JMH arguments
```

The result is `benchmarks/build/results/<flavor>.json`. A full run takes about eight minutes.
It needs the Android SDK the library builds with (`ANDROID_HOME`, or `sdk.dir` in
`local.properties`).

## Measuring a change

```bash
./scripts/benchmark-ab.sh              # against the merge-base with origin/main, jdk11
./scripts/benchmark-ab.sh main jdk8    # against any revision, either artifact
```

This builds the library at the base revision in a temporary worktree, runs the same benchmark
classes against the base AAR and the working tree's AAR in alternating rounds on this machine,
and prints a table from [`scripts/benchmark-compare.py`](../scripts/benchmark-compare.py):

- **Allocations are a gate.** They are close to deterministic, so a benchmark fails (exit 1)
  when every head fork allocated more than every base fork, by more than half a byte per call
  or 0.25%, whichever is larger. One newly boxed `int` on a log call is 16 bytes, about 1%, and
  fails. If an increase is intended, say why
  in the pull request; the check stays red on purpose and the reviewer decides.
- **Time is reported.** A benchmark is marked ⚠️ when it is slower by more than 5% and by more
  than the measurement error. Timings from shared machines are too noisy to fail a build on, so
  this is for a person to judge — rerun before believing a single ⚠️.

Never compare times from different machines or different days. That is why the A/B script
rebuilds and reruns the base every time instead of reading a stored number.

In CI the same script is the **Benchmarks** workflow. It takes about 15 minutes (the two
artifacts run in parallel), so it runs only on pull requests labelled `run-benchmarks` (and on
manual dispatch), and writes the table to the job summary.

## The committed baseline

[`baseline/`](baseline) holds a summary of a full run for each artifact, taken before the Kotlin
migration of the core started; [`baseline/README.md`](baseline/README.md) records the commit and
the machine. The per-change gate above compares against the merge-base, so a series of small,
individually accepted increases could add up unnoticed. The baseline is the fixed point that
shows the total: the Benchmarks workflow prints allocations against it on every run.

Only its **allocation** figures are comparable with a later run. Its times describe the machine
it ran on.

To regenerate it (after adding or changing a benchmark — never to make a regression disappear):

```bash
for flavor in jdk11 jdk8; do
  ./gradlew :benchmarks:jmh -Pflavor=$flavor
  python3 scripts/benchmark-compare.py summarize benchmarks/build/results/$flavor.json \
    --aar logback-android/build/outputs/aar/logback-android-$flavor-release.aar \
    --commit "$(git rev-parse HEAD)" > benchmarks/baseline/$flavor.json
done
```

## What these numbers do not tell you

- **They are HotSpot's, not ART's.** Android compiles and collects differently; a change that is
  neutral here is very likely neutral there, but effects that depend on R8 or ART (whether a
  Kotlin null-check intrinsic is removed, for instance) are invisible. A device run with Jetpack
  Microbenchmark is the check for those and is not part of this module yet.
- **`ConfigurationBenchmark` uses a different XML parser.** Android supplies the XmlPull
  implementation; here it is `xpp3`. Its result compares two builds of the library, not the
  library with a device.
- **Artifact size is not gated.** The baseline records each AAR's size, but nothing measures
  what the library adds to a minified app.

## Adding a benchmark

Put it in `src/main/java`, built with `Fixtures`: a `LoggerContext` created directly (not through
`LoggerFactory`, which would start the Android auto-configuration), output discarded unless I/O
is the point. Use only classes outside `ch.qos.logback.{classic,core}.android`, which need a
device. Check the setup with `Fixtures.requireOutput` or an equivalent, and regenerate the
baseline in the same pull request.
