# size-check

Measures what logback-android adds to an app that R8 has minified, and fails
if that grew by more than the approved percentage since a reference revision.
The library is part of other people's apps, so its size is part of its
contract.

## What is measured

`size-check` is a tiny application module (Java only, no AndroidX). It is
built as six release APKs, minified by the same R8:

| flavor | library |
|---|---|
| `without` | none (the Activity uses `android.util.Log`) |
| `current` | the release AAR built from this checkout |
| `reference` | the release AAR built from the reference revision |

each for `jdk11` (minSdk 26) and `jdk8` (minSdk 21). `current` and `reference`
share one source set, which makes an SLF4J call, and `assets/logback.xml`;
both also get `slf4j-api` and `kotlin-stdlib` at the versions the library
pins, declared identically, because an AAR file brings no POM. The AAR's own
consumer R8 rules (`proguard.txt` inside it) are what keep the library.

The size of an APK is the uncompressed size of every `classes*.dex` in it,
read from the zip. Per `jdk`:

    added(x) = dex(x) - dex(without)
    growth   = added(current) / added(reference) - 1

Only DEX is measured. The APKs with the library also carry non-DEX files that
`kotlin-stdlib` brings (`kotlin/*.kotlin_builtins` and similar resources),
about 54 kB uncompressed (55,669 bytes of non-DEX entries against 1,982 without the library), so DEX is not everything the library costs an app that
has no Kotlin of its own.

Both sides are built and minified in the same run, so the JDK, R8, the app's
Android Gradle plugin and `kotlin-stdlib` are shared, and no stored number
needs rescaling. What is not shared is how each AAR was compiled: the
reference AAR is built in a temporary worktree by the reference revision's own
build (its Kotlin Gradle plugin, its AGP, its compiler flags), the current AAR
by this checkout's. A change that only bumps the Kotlin plugin or AGP therefore
changes the current side's bytecode and not the reference's, and can move the
gate. When that happens the pull request that bumps it shows the growth; if the
toolchain is the cause, the owner re-pins `reference.properties` or accepts the
growth by raising `approvedGrowthPct`.

## Running it

    ./scripts/size-check.sh                  # against the pinned reference
    ./scripts/size-check.sh --reference REV  # against any commit, branch or tag

It builds the reference revision's AARs in a temporary git worktree, then this
checkout's AARs, then the six APKs (`-PsizeCheck` adds the module to the
build; without it the module does not exist, so `lint` and `assembleRelease`
are unaffected), then runs `scripts/size-check.py`, which prints a Markdown
table. The exit status is 1 if the gate or a self-check fails. The history up
to the reference must be present (`git fetch --unshallow`). CI runs it as the
`size_check` job of the Build workflow and writes the table to the job summary.

`--reference REV` is how a change reports its own difference against `main`.

## The gate

`size-check/reference.properties` holds `reference` (the revision) and
`approvedGrowthPct` (2). The check fails when `growth` of either `jdk` is
greater. If more growth is intended, the owner signs it off by raising
`approvedGrowthPct` in the pull request that needs it, so the job does not stay
red afterwards.

The reference is pinned once, to the last commit before the first
conversion of the library to Kotlin, and moves only if the owner decides to
accept the new size as the base. It is a commit on `main`, which stays
reachable after a squash merge.

## Self-checks

A measurement that measured nothing must fail rather than report 0.0%. Each
fails the run with a message saying what is wrong:

- The DEX of `current` and `reference` contains `Lch/qos/logback/classic/Logger;`.
  Otherwise the library is missing from the app: it was not put on the class
  path, or R8 removed it.
- The DEX of `without` contains none of `Lch/qos/logback/` or
  `Lorg/slf4j/`. Otherwise the library leaked into the baseline, and `added()`
  would be too small.
- `added(reference)` is at least 200,000 bytes. Otherwise the library was
  mostly removed, typically because its consumer R8 rules were not applied.
- An R8 `mapping.txt` exists for each of the six variants, i.e. R8 ran.

See `baseline.md` for the first figures and the toolchain they came from.
