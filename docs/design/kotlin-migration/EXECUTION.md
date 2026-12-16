# Kotlin migration of the core — execution plan

How the design in [`SPEC.md`](SPEC.md) gets carried out, phase by phase. The SPEC is
authoritative, and its decisions (§5) are not reopened here. Where this plan went beyond the
SPEC, the owner decided (§4) and the SPEC was amended to match.

The plan went through four rounds of adversarial review before any code was written. Facts
about what Kotlin compiles to were checked against `kotlinc` 2.4.21, not assumed.

## 1. Phases

| Phase | Milestone | What | PRs | Gate to enter |
|---|---|---|---|---|
| P0 | — | Design (#389) | 1 | — |
| P1 | M2.1 | Guardrails: API check, Kotlin style gate, minified-size check, serialization pins | 1 (#524) | none; touches no core source |
| P2 | M1.1, M0.8 | Reproduce #366 and #223 in Java tests, fix or close; 4.0.0 released | 1–2 | — |
| P3 | M2.2 | Tier A: batches 1–4 (131 files), then a 4.x minor | 4 | P1 merged, P2 done, 4.0.0 out |
| P4 | M2.3 | Tier B: batches 5–8 (158 files); M1.2 before batch 6; then a 4.x minor | 4 (+1 for M1.2) | P3 released |
| P5 | M2.4 | Tier C: batches 9–12 (121 files); then a 4.x minor | 4 | P4 released |
| P6 | M2.5 | Tier D: batches 13–14 (12 files); device benchmark before and after; then a 4.x minor | 2 | P5 released; reference device named (SPEC §6) |
| P7 | M2.6 | Idiom pass; breaking changes go to 5.0.0 | several | P6 released |

No core file converts before P3. Three recorded decisions say so: the API reference is taken
first (SPEC §3.3), M1.1 lands in Java before batch 1 (decision 9), and batches do not stack
(SPEC §3.2).

**Branches.** The migration lands on `kotlin-migration`, not on `main`, so that `main` can be
released at any time without waiting on it. The design (#389), the guardrails (#524) and every
batch are pull requests against `kotlin-migration`; Build, Static Analysis and CodeQL run on
those pull requests and on pushes to it, as they do for `main`. Fixes and releases go to `main`
as before, and `main` is merged into `kotlin-migration` before each batch starts, so the branch
never falls far behind and Phase 1's Java fixes reach the code before it converts. When a tier
is complete and green, `kotlin-migration` is merged into `main` in one pull request, and that
is the 4.x minor.

## 2. P2 — before the first conversion

- M1.1: reproduce #366 and #223 with tests against the current code (`AndroidContextUtil` is
  already Kotlin; `FileUtil` in `core/util` is batch 1); close or fix in Java. Its own PR.
- 4.0.0 (M0.8) is released.
- Open toolchain updates (Kotlin plugin, AGP) merge before P3 starts, not during a batch
  (SPEC §8).
- `size-check/reference.properties` is re-pinned to the head of `main` just before batch 1, so
  that Phase 1's Java fixes and the 4.0.0 release do not count as migration growth.

## 3. P3–P6 — the per-batch protocol

Each batch is one PR against `kotlin-migration`, started only when the previous batch is merged.

1. **Start**: the phase-start skill; merge `main` into `kotlin-migration`, and confirm every
   gate is green there.
2. **Split** the batch's files into disjoint groups of 8–12 along dependency clusters, one
   worker per group. Java and Kotlin compile together, so groups integrate independently.
   Builds on one machine run one at a time.
3. **Commit 1 — conversion.** There is no headless Java-to-Kotlin converter, so "mechanical"
   means a constrained transliteration: one `.java` becomes one `.kt` at the same package path
   under `src/main/kotlin` (`git mv`, then rewrite), with the same declaration order, statement
   order and control flow, and no idioms. The rules are SPEC §3.7 plus:
   - **Statics-only and mixed classes become `open class X { companion object { @JvmStatic … } }`,
     not `object X`.** `object` removes the public constructor and makes the class final;
     `LoaderTest` and `OptionHelperTest` call `new Loader()` and `new OptionHelper()`. A Java
     private constructor stays private (`EnvUtil`). (§4 item 1.)
   - **Constants are `const val`** (primitives and strings); other static fields are
     `@JvmField`.
   - **Protected and public instance fields are `@JvmField`** (47 protected ones, such as
     `ContextAwareBase.context`): a Kotlin property would make the field private.
   - **Parameters of public, protected and `internal` members are nullable in Tiers A–D**, even
     where the Java rejected null. A Kotlin not-null parameter throws `NullPointerException`
     before the body runs, where `AppenderAttachableImpl.addAppender` throws
     `IllegalArgumentException` and a test asserts it. Tightening is M2.6 (decision 4). Type
     parameters stay unbounded (`<T>`, never `<T : Any>`). (§4 item 2.) Kotlin leaves no
     choice in two places: the array of a `vararg`, which `apiCheck` exempts, and the
     parameters of an overridden `java.util` collection method (`addAll(Collection)`), which
     need a line each in `approved-changes.txt`.
   - **A varargs method stays `vararg`.** Passing `(Object[]) null` to it changes from tolerated
     to an NPE (§4 item 3).
   - **Returns** are non-null only for a `final` member whose Java can never return null, and
     always nullable for an open or abstract member: appender, layout, encoder, filter,
     converter and action bases are extended by users (`Converter.convert` is abstract, and
     `FormattingConverter` already handles a null from it). A Kotlin caller sees today's
     `Logger!` and dereferences it, so `Logger?` on `LoggerContext.getLogger` would stop
     compiling in a 4.x minor. Commit 2 never removes a null check on a value that came from an
     open member. (§4 item 2.)
   - **Generic parameters keep Java's invariance** with `@JvmSuppressWildcards`
     (`List<@JvmSuppressWildcards Marker>`), including on an override of a Java method, which
     gets a wildcard otherwise (`TurboFilter.decide` and its subclasses). Never `MutableList`
     for this: it rejects a Kotlin caller's read-only list.
   - **Every checked exception keeps its `@Throws`.**
   - **No Kotlin collection or function object as the runtime value of a serialized field**;
     `java.util` implementations only (`LoggingEventSerializationTest` rejects a foreign class
     through the hardened stream).
4. **Machine checks on commit 1**:
   - `./gradlew apiCheck`: the frozen reference holds, or each difference has a line in
     `approved-changes.txt` that the PR description repeats; the refreshed dump's additions are
     only of the kinds listed in §4 item 3.
   - A full-member diff for package-private members, which the API dump does not cover:
     `javap -p` of every class of the same variant, before against after. Not committed.
   - `testJdk11DebugUnitTest`, `testJdk8DebugUnitTest`, `verifyCoverage`, `ktlintCheck`,
     `./scripts/size-check.sh`, and `./scripts/benchmark-ab.sh` on both flavors.
5. **Review**: each group's diff is read side by side with the deleted Java, then a fresh
   reviewer looks only for behavior changes. Fix rounds until clean.
6. **Commit 2 — idiomatization**, once commit 1 is green; every gate runs again.
7. **PR**: a draft, with the SPEC §3.7 checklist filled in per file, the Java blob SHAs in the
   commit message, the size and benchmark tables, and the "deferred work considered" note.

After each tier: compare the benchmarks with `benchmarks/baseline/`, and release a 4.x minor.

## 4. Decisions and what is still open

Decided by the owner on 2026-12-15, in the M2.1 review (#524); recorded as SPEC decisions
13–17.

1. **Utility classes are `open class` with a `companion object`, not `object`** (§3).
2. **Nullability in Tiers A–D**: no not-null parameter on an existing public, protected or
   internal member; returns non-null only where final and never null (§3).
3. **What may change in the API within a 4.x minor:**
   - A `static` method becomes `static final`, which `@JvmStatic` makes unavoidable; built into
     `apiCheck`. A Java subclass that hides the static stops compiling.
   - Additions a conversion produces, which show as drift and are accepted by `apiDump`:
     `Companion` fields and `X$Companion` classes (statics) and `getEntries()` on every
     converted enum. No `XKt` facade classes: everything stays in classes.
   - `COWArrayList` converts in batch 1 as a Kotlin `MutableList`, with the nine differences
     Kotlin gives no way around, each a line in `approved-changes.txt`: the `KMutableList`
     marker interface (in the supertypes and in the class signature), final `size()` and
     `remove(int)` bridges, and not-null parameters on `addAll` (both), `containsAll`,
     `removeAll` and `retainAll`. Its constructor and `toArray(T[])` keep nullable parameters.
   - Behavior: `(Object[]) null` passed to a varargs method becomes an NPE.
4. **`-jvm-default=no-compatibility`**, set in M2.1. A converted interface with a method body
   compiles to a JVM default method and nothing else, as javac does it; the compiler's default
   mode would add a public `X$DefaultImpls` class that could not be dropped later. The only
   Java `default` method today is `ILoggingEvent.getMarkerList()` (batch 9).
5. **CI holds the frozen files.** A pull request that changes or deletes `pre-migration.api`
   or `pre-migration.signatures` fails (`scripts/check-frozen-api.sh`).

Still open:

- **The reference device** (SPEC §6), before P6.

## 5. Risks of executing this with agents

| Risk | Mitigation |
|---|---|
| A transliteration by a language model is not mechanical; it can change behavior plausibly | The Java tests at 100% line and branch coverage, the API check with its frozen reference, the serialization pins, the full-member diff, and a side-by-side review per file |
| A regenerated file turns a red check green and launders a break | The frozen `pre-migration.*` files, compared class by class and member by member, with every accepted difference a reviewed line; serialization fixtures with no regeneration switch |
| Parallel workers edit the same files | File ownership per group; shared docs and build files belong to whoever integrates |
| A gate that never fails | Each gate was shown to fail on a seeded break when it was built (the API check's list is in `logback-android/api/README.md`); repeat them after changing a gate |
| Toolchain churn moves the size numbers | The size reference is rebuilt and measured in the same run, with the same JDK and R8; a Kotlin plugin or AGP bump is merged between batches, where its own PR shows what it costs |
