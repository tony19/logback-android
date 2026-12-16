# Kotlin migration of the core — design

Status: draft
Requirements served: R8, R9, R10
Milestone: M2.1–M2.6

Last checked against `main`: 2026-12-14 (after #518).

How it is carried out, phase by phase and batch by batch: [`EXECUTION.md`](EXECUTION.md).

## 1. Problem

The Android layer (`ch.qos.logback.{classic,core}.android`, 8 files) has been Kotlin since
#388. Everything else is still Java:

| Sources | Files | Notes |
|---|---|---|
| Main, Java | **422** | `ch.qos.logback.core` 289, `ch.qos.logback.classic` 128, `org.slf4j.impl` 5 |
| Main, Kotlin | **8** | the Android layer |
| Tests, Java | **577** | the interop oracle (§3.4) |
| Tests, Kotlin | **7** | tests of the Android layer |

Two things make that worth changing.

- **One source tree, two bytecode floors.** Both artifacts build from the same sources, and the
  `jdk8` flavor compiles with `release = 8`, so every Java file is held to Java 8 syntax. javac
  cannot emit Java 8 bytecode from newer source. Kotlin can: the same file compiles to Java 8
  bytecode for `logback-android-jdk8` and Java 11 for `logback-android`
  (`logback-android/build.gradle`, the `KotlinCompile` block), so the language the code is
  written in stops being set by the oldest artifact.
- **One language.** A contribution to an appender today crosses Java (the appender), Kotlin
  (the Android layer it calls) and two sets of idioms. Null-safety at the Joran and
  configuration boundaries, where configuration is untrusted input, is checked by hand.

**Speed is not a reason.** Kotlin and Java compile to the same bytecode and run on the same
runtime; a straight conversion is performance-neutral at best. The migration has to *prove*
it is not slower (§3.3, R9), not claim that it is faster.

## 2. Upstream

The Java sources are a port of [logback](https://github.com/qos-ch/logback) **1.2.x**.
Upstream has moved to the 1.3/1.4/1.5 lines (Java 8+/11+, Jakarta, substantially restructured),
so line-by-line merges from upstream were already impractical before this work.

Converting the port ends textual diffability with upstream for good: an upstream fix can no
longer be applied as a patch. Names and behavior survive (class, method and package names do
not change; §4), and they are what the reworded constraint in `docs/PLAN.md` §2 now asks for:

> Ported classes, in Java or converted to Kotlin, keep upstream logback's class, method and
> package names and its behavior, so a fix can be found and ported by hand. Textual diffs
> against upstream are no longer a goal.

`.github/copilot-instructions.md` and the phase-start skill say the same (decision 7).

Each conversion commit records the final Java blob SHA of the file it replaces, so the history
of a converted class can still be followed back to the port.

## 3. Design

### 3.1 Behavior preservation is the prime directive

- A conversion commit changes **language, not behavior**. A bug found while converting is fixed
  in a separate Java-side change first, so the Java tests validate the fix, and the file is
  converted afterwards.
- **Keep Java's null-tolerance.** logback tolerates null widely (`OptionHelper`, pattern
  converters, appender attach/detach). Turning a tolerated null into a `NullPointerException`
  from a non-null Kotlin parameter is the most likely way this migration breaks an app at run
  time. In Tiers A–D **no parameter of a public, protected or internal member becomes
  not-null**, even where the Java code rejected null: a Kotlin not-null parameter throws
  `NullPointerException` before the body runs, where the Java threw something else
  (`AppenderAttachableImpl.addAppender` throws `IllegalArgumentException`, and a test asserts
  it). A return is non-null only on a `final` member that can never return null; open and
  abstract members return nullable. `apiCheck` enforces the parameter half. Tightening is
  M2.6 (decision 14). No `!!`; no `lateinit` on a property Joran sets by reflection.
- **Both floors hold.** Converted code compiles to Java 8 bytecode for the `jdk8` flavor and
  calls no library API newer than Java 8 or Android API 21 without an `SDK_INT` guard. Kotlin
  does not check this; Android Lint's `NewApi` does, and stays an error for both flavors.
- **Standard library only.** `kotlin-stdlib` is already a runtime dependency (from 4.0.0),
  pinned by `coreLibrariesVersion`. No `kotlin-reflect`, no `kotlinx-*` (`docs/PLAN.md` §2).

### 3.2 Small, always-green batches

- One pull request per batch (§3.6): roughly 15–45 files. A single large PR is unreviewable and
  cannot be bisected.
- **Two commits per batch during review.** Commit 1 is the mechanical conversion (the IDE's
  Java-to-Kotlin output, minimally corrected, same structure). Commit 2 is idiomatization
  (properties, `when`, `use`, collection operators). A reviewer can check commit 1 nearly line
  by line and judge commit 2 on taste.
- Batches do not stack: the API dump and the benchmark comparison both assume the previous
  batch is merged.
- Each batch follows `.claude/skills/phase-start/SKILL.md`, and moves its packages' entries in
  `docs/architecture/components.md` from "Java" to "Kotlin" in the same commit
  (`.claude/skills/architecture-sync/SKILL.md`). `scripts/check-architecture-docs.sh` already
  reads both `src/main/java` and `src/main/kotlin`.

### 3.3 Guardrails

What is in place. M2.1 added the rows marked with it; only the on-device benchmarks are
still to come.

| Guardrail | State | Where |
|---|---|---|
| Unit tests on both flavors | ✅ | CI `testJdk11DebugUnitTest`, `testJdk8DebugUnitTest` |
| 100% line and branch coverage of every class, Java and Kotlin | ✅ | `./gradlew verifyCoverage` (#481, #477) |
| Bytecode level of each artifact | ✅ | CI "Verify bytecode targets" |
| Consumer build of both artifacts | ✅ | CI "Test App" (`tony19/logback-test-app`) |
| Architecture map and dependency rules | ✅ | `scripts/check-architecture-docs.sh` |
| Performance baseline and allocation gate | ✅ | `benchmarks/`, `scripts/benchmark-ab.sh`, CI "Benchmarks" (M0.9, #518) |
| Java API of the Kotlin Android layer | ✅ | `JavaApiSignaturesTest` (8 classes, by reflection) |
| Public API of the whole library | ✅ M2.1 | `./gradlew apiCheck`, CI "Build"; `logback-android/api/` |
| Kotlin style | ✅ M2.1 | `./gradlew ktlintCheck`, CI "Static Analysis" |
| Size of a minified app | ✅ M2.1 | `./scripts/size-check.sh`, CI "Size of a minified app" |
| Serialized form of every `Serializable` class | ✅ M2.1 | `SerializationPinsTest` |
| **On-device benchmarks** | ⬜ M2.5 | see below |

- **API dump (M2.1).** `JavaApiSignaturesTest` lists signatures by hand, which does not scale to
  422 classes. `./gradlew apiCheck`, a blocking step of CI "Build", dumps the public and
  protected API of the release classes of both flavors (the `classes.jar` of each AAR, Java and
  Kotlin alike) and compares it with the files in `logback-android/api/`:
  - `logback-android.api` is the current API, rewritten by `./gradlew apiDump`. A difference
    from it is *drift*; refreshing it is how an addition gets reviewed.
  - `pre-migration.api` and `pre-migration.signatures` were taken from the unconverted library
    and are never edited: they are the reference for the whole migration, `apiDump` cannot
    clear a difference from them, and CI fails a pull request that touches them (decision
    17). The second file holds what the dump's text format cannot
    say: generic signatures, `throws` clauses, constant values, varargs, and which parameters
    are not-null.
  - `approved-changes.txt` holds each accepted difference from the frozen files as one exact
    fact per line. A line that no longer matches a difference fails the check, so approvals
    do not pile up.

  One difference is built in: a `static` method that becomes `static final`, which is what
  `@JvmStatic` in a companion produces. No parameter may *become* not-null (the Android layer,
  already Kotlin, has eleven that are); the array of a varargs parameter is exempt, since
  Kotlin cannot make it nullable. `logback-android/api/README.md` has the full rules and the
  list of edits that re-verify the check.

  The tool (decision 11): neither candidate works here as a plugin.
  binary-compatibility-validator 0.18.1 applies but registers no dump task for this project,
  whose variants are `jdk11Release` and `jdk8Release`; the Kotlin Gradle plugin's ABI
  validation (2.4.21), going by its code rather than a run, wires only a compilation named
  `release` and takes no Java class files.
  `gradle/api-check/ApiTool.java` calls the dumper both are built on (the Kotlin Build Tools
  ABI validator, pinned separately from the plugin) and does the comparison itself.

  A trial conversion of `COWArrayList` and `StringCollectionUtil`, thrown away, showed what a
  batch should expect: 17 differences, all of them Kotlin's doing rather than the author's.
  A Kotlin `MutableList` gains the supertype `kotlin.jvm.internal.markers.KMutableList` and
  final `size()` and `remove(int)` bridges; parameters that Java left unannotated become
  not-null, including those of overridden collection methods, where Kotlin gives no choice.
  With the 17 lines pasted into `approved-changes.txt` the check, ktlint and the unit tests
  passed.
- **Kotlin style gate (M2.1).** Checkstyle and PMD run on Java sources only. ktlint 1.8.0 with
  the `intellij_idea` code style (the same as `kotlin.code.style=official`) is a blocking step
  of CI "Static Analysis": `./gradlew ktlintCheck`, and `./gradlew ktlintFormat` to fix what
  it can. ktlint formats as well as checks, and runs from a plain `JavaExec` task with no
  third-party Gradle plugin. The existing Kotlin sources were formatted once, with no change
  to their bytecode. The KDoc rule is off, because the license headers are `/** */` comments.
- **Size of a minified app (M2.1).** `size-check/` is a minimal app, part of the build only
  with `-PsizeCheck`, built with R8 three ways for each artifact: without the library, with
  the library from this tree, and with the library built from a pinned reference revision
  (`size-check/reference.properties`: the last commit of `main` before the migration).
  `./scripts/size-check.sh` reports the DEX bytes each adds over the app without the library
  and fails when this tree adds over 2% more than the reference; the CI job posts the table
  to its summary. The reference is rebuilt in the same run rather than read from a stored
  number, so both sides share the JDK, R8 and `kotlin-stdlib`. They do not share the library's
  own build: the reference is compiled by its revision's Kotlin plugin and AGP, so a bump of
  either can move the figure by itself, and shows in that bump's PR. `size-check/baseline.md`
  has the first figures (453,980 bytes for jdk11 and 455,456 for jdk8 on CI's JDK 17; about
  1,450 fewer when JDK 21 compiles the library). It is also the first automated minified
  build, which R7 lacked; nothing runs the minified app yet.
- **Serialized form (M2.1).** `SerializationPinsTest` pins, for each of the 35 `Serializable`
  classes, its `serialVersionUID`, its serializable fields in stream order, and the presence
  and visibility of `writeObject`, `readObject`, `readResolve` and `writeReplace`; and it reads
  three streams written by the unconverted classes through `HardenedLoggingEventInputStream`,
  field for field. An earlier draft left this to batch 7; it is here because Tiers A and B
  already convert `Serializable` classes (`core/util`, `core/spi`, `core/rolling`), and the
  streams have to be written before any class converts. The fixtures in
  `src/test/input/serialization/` are never regenerated.
- **On-device benchmarks (M2.5).** The JMH numbers are HotSpot's. Once before Tier D and once
  after it, run the log-call, `getLogger` and configuration benchmarks under Jetpack
  Microbenchmark on one reference device, and record both in the Tier D PRs. Manual: it needs a
  physical device, so it is not part of CI. The device is the one open question (§6).
- **Coverage is a gate on the conversion too.** `verifyCoverage` requires every line *and
  branch*. Kotlin generates branches Java does not (null checks, `when` fall-through, default
  arguments, `lateinit` checks), so a faithful conversion can drop below 100% without losing a
  test. #477 dealt with this for the Android layer; each batch budgets for it, and the answer
  is a test or simpler code, never an exclusion.
- **Performance.** Every batch runs the Benchmarks workflow (label `run-benchmarks`, about 15
  minutes) or `./scripts/benchmark-ab.sh` locally. Allocations per call must not grow; a time
  regression marked ⚠️ is explained in the PR. After each tier the workflow's comparison with
  `benchmarks/baseline/` shows the total drift since before the migration.
  `benchmarks/README.md` has the rules and the limits (HotSpot, not ART).

### 3.4 Tests stay Java

The 577 Java test files are the interop oracle: while they compile and pass unchanged against
converted sources, Java consumers keep working. Converting tests together with sources would
destroy that signal. They stay Java after the migration too, at least until a later major
version (decision 12): most apps call the library from Java or through SLF4J, so Java tests are
the closest to how it is used, and converting them gives users nothing.

A test that reaches a package-private member keeps working only if the converted member is
`internal` with a pinned `@JvmName` (§3.7); that is part of the batch, not a reason to edit the
test's assertions.

### 3.5 Order: bottom-up, riskiest last

Leaf and utility packages first; the reflection- and concurrency-heavy centre (`joran`, `net`,
the `classic` root) last. Early batches calibrate the checklist on low-risk code; by the time
the hard packages convert, everything they depend on is already Kotlin; and the hottest path is
converted by the most rehearsed process.

### 3.6 Batches

File counts are from `main` on 2026-12-14 and sum to 422. Order within a tier can change; tiers
land in order.

| # | Batch | Files | Watch for |
|---|---|---:|---|
| | **Tier A — core leaves (M2.2)** | | |
| 1 | `core/util` | 26 | Statics (`OptionHelper`, `Loader`, `CachingDateFormatter`) → `open class` with a `companion object` and `@JvmStatic` (decision 13); `COWArrayList` as a Kotlin `MutableList` (decision 15); `FileUtil` calls into the Android layer; classloader handling in `Loader` |
| 2 | `core/{helpers,hook,property,boolex,filter,encoder,html,read,recovery,subst}` | 31 | `subst` is the `${...}` parser, with subtle tokenizer behavior; `recovery` holds the resilient output streams that file and syslog appenders write through |
| 3 | `core/status`, `core/spi` | 29 | `ContextAwareBase` and `ContextAware` have the highest fan-in in the codebase; `FilterReply`, `LifeCycle` are implemented from Java tests and by users |
| 4 | `core/pattern` (+ `color`, `parser`, `util`) | 45 | Converters are instantiated by class name: exact FQCNs and public no-arg constructors |
| | **Tier B — core engine (M2.3)** | | |
| 5 | `core` root | 17 | `AsyncAppenderBase` (worker thread, interrupts), `AppenderBase` vs `UnsynchronizedAppenderBase` (locking), `CoreConstants` (`const val` vs `@JvmField`) |
| 6 | `core/rolling` (+ `helper`) | 36 | Timing-sensitive tests; durability on abrupt death (#427, #415); open issues #135, #371 (M1.2) live here |
| 7 | `core/net` (+ `server`, `ssl`) | 44 | Java serialization (`HardenedObjectInputStream`); SSL beans set by Joran; `core/net/ssl` imports `android.*`; CodeQL fixes #479, #482 |
| 8 | `core/joran` (+ `action`, `event`, `spi`, `util`), `core/sift` | 61 | The reflection engine itself (`PropertySetter`, bean introspection, adders). Until it converts, every converted class must look like a Java bean to it |
| | **Tier C — classic (M2.4)** | | |
| 9 | `classic/spi`, `classic/util` | 25 | `LoggingEvent` and `ThrowableProxy` are allocated on every enabled log call: `LogCallBenchmark`. Most of the library's `Serializable` classes are here |
| 10 | `classic/pattern` (+ `color`), `classic/html` | 34 | Converters by FQCN again; `%highlight` (#432) |
| 11 | `classic/{joran,turbo,db,sift,selector,filter,boolex,log4j,layout,encoder}` | 42 | Joran actions are registered by class; `ReconfigureOnChange*` call into the Android layer |
| 12 | `classic/net` (+ `server`) | 20 | Socket receivers that deserialize events; SMTP and SSL beans |
| | **Tier D — hot path and binding (M2.5)** | | |
| 13 | `classic` root | 7 | `Logger`, `LoggerContext`, `PatternLayout`: the hottest code and the highest fan-in from apps. `LogCallBenchmark.disabledLevel` and `GetLoggerBenchmark` guard it |
| 14 | `org.slf4j.impl` | 5 | SLF4J finds these by exact name: `LoggerServiceProvider` through `ServiceLoader`, `StaticLoggerBinder` for 1.7 clients (`getSingleton()`, `REQUESTED_API_VERSION`). Shapes must not change (R1) |

**Before Tier A and B:** the open-issue milestones of Phase 1 land first where they touch the
same code (decision 9): M1.1 (#366, #223) before batch 1, M1.2 (#135, #371) before batch 6.

After each tier: compare the benchmarks with the committed baseline, and release a 4.x minor
(decision 8). Tier D is also measured on a device before and after (§3.3).

**M2.6 — idiom pass.** Once platform types are gone end to end, tighten nullability where the
call graph proves it, and review the API dump as a whole for anything worth a deliberate,
deprecated-first change. Changes that break the Java API ship only in 5.0.0 (decision 8).

### 3.7 Per-file checklist

Each batch PR confirms these for every converted file.

**Joran and XML configuration** (anything configurable from `logback.xml`):

- [ ] Each configurable property compiles to the same `getX()`/`setX(T)` (or `isX()`) as
      before. Primitives stay primitives (`Int`, not `Integer`); watch `is`-prefixed names.
- [ ] Adder methods (`addAppender`, `addFilter`, …) keep their names and are not turned into
      properties.
- [ ] The public no-arg constructor is still there.
- [ ] The class keeps its fully qualified name. Configurations, converter maps, action
      registries and `consumer-rules.pro` all refer to classes by string.
- [ ] `logback.xsd` still describes the element (`LogbackSchemaTest`, R3).

**Java interop:**

- [ ] Statics: `companion object` with `@JvmStatic` methods and `@JvmField` or `const` fields,
      so Java call sites compile unchanged. The class stays an `open class`, never an `object`,
      which would remove its public constructor.
- [ ] Package-private members used by same-package tests: `internal`, with `@JvmName` where
      Kotlin would mangle the name.
- [ ] Single-method interfaces implemented from Java: `fun interface`.
- [ ] Checked exceptions in the Java signature: `@Throws`.
- [ ] `open` wherever the Java class or member could be overridden. Appender, layout, encoder,
      filter and converter bases are extended by users.
- [ ] `explicitApi()` is satisfied without widening visibility.
- [ ] `apiCheck` passes. Each line added to `approved-changes.txt` is explained in the PR, and
      a refreshed `logback-android.api` shows additions only.

**Serialization** (`classic/spi`, `core/net`, and the few `Serializable` classes elsewhere):

- [ ] `serialVersionUID` has the same value.
- [ ] `readObject`, `writeObject` and `readResolve` keep their signature and visibility
      (`Logger.readResolve` is `protected`).
- [ ] Field names, order and types are unchanged.
- [ ] `SerializationPinsTest` passes with its fixtures untouched.

**Concurrency:**

- [ ] `synchronized` methods → `@Synchronized`; `synchronized (x)` blocks → `synchronized(x) {}`
      on the same monitor.
- [ ] `volatile` → `@Volatile`.
- [ ] `wait`/`notify` on `this`: restructured onto an explicit lock in a Java commit first.
- [ ] Interrupt handling is unchanged (`AsyncAppenderBase`).

**Nullability:**

- [ ] No parameter of a public, protected or internal member is not-null; a return is non-null
      only on a final member that never returns null (§3.1).
- [ ] No `!!`; no `lateinit` on a property Joran sets.

**Hygiene:**

- [ ] The license header is carried over, and Javadoc becomes KDoc.
- [ ] `verifyCoverage` passes for both flavors with no new exclusion.
- [ ] `ktlintCheck` passes, and the size check stays within the approved growth.
- [ ] The commit message records the Java blob SHA of each replaced file.

## 4. Compatibility

- **Both artifacts.** Every batch builds, tests and holds 100% coverage on `jdk8` (Java 8
  bytecode, minSdk 21) and `jdk11` (Java 11 bytecode, minSdk 26). The benchmarks run against
  both.
- **Public API.** The aim is that no Java consumer recompiles: the API dump (§3.3) does not
  change across Tiers A–D, which is what lets them ship in 4.x minors. Anything that has to
  change gets a `@Deprecated` transition (`docs/PLAN.md` §2) and is deferred to M2.6, and its
  removal to 5.0.0.
- **Kotlin consumers.** The library publishes Kotlin 2.3 metadata and depends on
  `kotlin-stdlib` 2.3.x, so apps need a Kotlin 2.2 or newer compiler. As more classes become
  Kotlin this constraint covers more of the API; raising the pin stays a deliberate change.
- **Existing configurations.** Unchanged: class names, property names and `logback.xsd` do not
  move.
- **R8.** `consumer-rules.pro` keeps `ch.qos.logback.**` by name, which is language-neutral.
  M1.3 (#344, #352) covers the known minified-build bugs; the size check added in M2.1 is the
  first automated minified build (R7).
- **Size.** Converted classes add Kotlin metadata and intrinsic calls. The size check (§3.3)
  measures what that does to a minified app, against a baseline taken before conversion.

## 5. Decisions already made

1. **Convert the whole port, not only the Android layer.** Stopping at the Android layer leaves
   98% of the code under the Java 8 syntax floor and two languages in every change; converting
   only some packages keeps both costs and loses upstream diffability anyway. Upstream 1.2.x is
   end-of-life, so what is given up is small. The reason is maintainability and one source
   tree across two bytecode floors, not speed (§1).
2. **`kotlin-stdlib` is an accepted runtime dependency**, and the only Kotlin one
   (`docs/PLAN.md` §2; ships from 4.0.0).
3. **The performance baseline is taken before any core file converts** (M0.9, #518), and
   allocations per call are a gate on every batch.
4. **Behavior first, idiom second**: two commits per batch, and idiom-driven API changes wait
   for M2.6.
5. **Tests stay Java** while the sources convert (§3.4); see also decision 12.
6. **CI is GitHub Actions only.** CircleCI and Codacy, which an earlier draft of this document
   waited on, are gone (#411, #436).
7. **Upstream parity means names and behavior, not text.** Ported classes keep upstream's
   class, method and package names and its behavior, so an upstream fix can be found and ported
   by hand; textual diffs against upstream are no longer a goal. `docs/PLAN.md` §2,
   `.github/copilot-instructions.md` and the phase-start skill were reworded to match, so that
   neither a contributor nor a reviewer treats a conversion as a parity violation.
8. **Versioning: release 4.0.0 first, then ship the conversion in 4.x minors.** 4.0.0 (M0.8)
   is released with the breaks it already has, without waiting for the migration. Each tier is
   released as a 4.x minor, which the API dump makes safe: Tiers A–D do not change the public
   Java API. Anything that has to break waits for M2.6 and ships in 5.0.0. A major version is
   kept for a real break, so that users can trust what one means.
9. **Fix known bugs in Java before converting their code.** Phase 1 lands before the batches
   that touch the same packages (M1.1 before batch 1, M1.2 before batch 6). Each issue is first
   reproduced with a test, since several may already be fixed; the conversion then starts from
   code with no known open defect, and the fix is checked by the Java tests it was written
   against.
10. **Measure size automatically, and the device by hand.** A minified-app size check is added
    in M2.1, before any conversion, because it is cheap and runs in CI. The on-device benchmark
    runs manually, once before and once after Tier D, the tier that converts the hot path.
11. **The API-dump tool is chosen in M2.1 by what works**: binary-compatibility-validator first,
    the Kotlin Gradle plugin's ABI validation if the first cannot dump both flavors. Either
    records the same thing; the M2.1 PR says which was used. Neither worked as a plugin, so
    M2.1 calls the dumper they share directly (§3.3).
12. **The Java tests stay Java**, after the migration as well, at least until a later major
    version (§3.4).
13. **A class of statics becomes an `open class` with a `companion object`, not an `object`.**
    `object` removes the public constructor and makes the class final; `LoaderTest` and
    `OptionHelperTest` call `new Loader()` and `new OptionHelper()`, and so may users.
14. **No nullability is tightened in Tiers A–D** (§3.1): no not-null parameter on an existing
    public, protected or internal member, and non-null returns only on final members that
    never return null. An earlier draft allowed tightening where the Java already threw; that
    changes which exception is thrown. Tightening is M2.6.
15. **What a 4.x minor may change in the Java API**, all of it Kotlin's doing rather than a
    choice: a `static` method becomes `static final`; `Companion` fields, `X$Companion`
    classes and enum `getEntries()` are added; `(Object[]) null` passed to a varargs method
    throws; and `COWArrayList`, as a Kotlin `MutableList`, gains the `KMutableList` marker
    interface, final `size()` and `remove(int)`, and not-null parameters on five overridden
    collection methods. Everything else is held by `apiCheck`, and each exception to it is a
    line in `approved-changes.txt`. No top-level functions, so no `XKt` classes.
16. **`-jvm-default=no-compatibility`**, set in M2.1: an interface method with a body compiles
    to a JVM default method and nothing else, as javac does it. The compiler's default mode
    also emits a public `X$DefaultImpls` class, which the Java interface never had and which
    could not be removed once shipped. Setting it changed only the Kotlin metadata of the two
    existing Kotlin interfaces (`Clock`, `SQLiteLogCleaner`); their members and bytecode are
    the same, and neither had a `DefaultImpls`.
17. **CI holds the frozen API files**: a pull request that changes or deletes
    `pre-migration.api` or `pre-migration.signatures` fails (`scripts/check-frozen-api.sh`).

## 6. Open questions

1. **Which reference device** runs the on-device benchmarks (decision 10)? One fixed model,
   API level and clock setting, kept for the whole migration. Owed by the maintainer before
   Tier D (M2.5).

## 7. Tests

- Behavior: the existing unit tests on both flavors (`testJdk11DebugUnitTest`,
  `testJdk8DebugUnitTest`), unchanged, with `verifyCoverage` at 100%.
- Public API (R10): `./gradlew apiCheck` against the frozen pre-migration API in
  `logback-android/api/` (M2.1); `JavaApiSignaturesTest` for the Android layer.
- Configuration by reflection: `ContextInitializerTest`, the Joran tests, `LogbackSchemaTest`.
- SLF4J binding (R1): `InitializationOutputTest`, `RecursiveInitializationTest`.
- Serialization: `HardenedObjectInputStreamTest`, `SocketAppenderMessageLossTest`,
  `ServerSocketReceiverTest`; `SerializationPinsTest` reads bytes written by the unconverted
  classes (M2.1).
- Performance (R9): the `:benchmarks` JMH suite, `benchmarks/baseline/`, CI "Benchmarks".
- Consumers (R8): CI "Test App", and "Verify bytecode targets".

## 8. Risks

| Risk | Likelihood | Impact | Mitigation |
|---|---|---|---|
| Joran silently stops setting a property (the configuration parses, the value is ignored) | Medium | High | §3.7 checklist; the Java tests; per converted bean, a test that every XML attribute lands on it |
| `NullPointerException` from over-tightened nullability | Medium | High | §3.1 policy; a 4.x minor after each tier, so problems surface one tier at a time |
| Public API drifts and breaks Java consumers | Medium | High | API dump gate (M2.1) |
| A hot path gets slower or allocates more | Medium | Medium | Benchmarks on every batch, allocation gate, comparison with the baseline per tier; hot path converted last |
| Coverage gate fails on Kotlin-generated branches | High | Low | Budgeted per batch (§3.3); tests or simpler code, no exclusions |
| Serialized streams stop being readable between versions | Low | Medium | §3.7 serialization items; `SerializationPinsTest` (M2.1) |
| A minified app breaks or grows | Low | Medium | M1.3; the size check from M2.1 on every batch |
| Timing-sensitive tests erode trust in green CI | Medium | Medium | The test-retry plugin already retries failed tests only; de-flaking stays its own commit |
| Toolchain churn mid-migration (Kotlin plugin, AGP) | Medium | Low | Dependabot PRs merge between batches, not during one; the published Kotlin level is pinned separately from the plugin |
