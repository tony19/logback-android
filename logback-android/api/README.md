# Public API reference

These files record the public and protected JVM API of the library (everything under
`ch.qos.logback.**` and `org.slf4j.impl.**`, Java and Kotlin alike) as published: the
`classes.jar` inside the `jdk11Release` and `jdk8Release` AARs. Kotlin `internal` members,
which are public in bytecode under a variant-specific name, and synthetic accessors are left
out, so both flavors produce the same files.

| File | Written by | Holds |
|---|---|---|
| `logback-android.api` | `./gradlew apiDump` | The current API, one block per class, in the binary-compatibility-validator text format. |
| `pre-migration.api` | nobody, ever | The same dump, taken before the first Java file was converted to Kotlin. |
| `pre-migration.signatures` | nobody, ever | What that text format cannot say, taken at the same time (below). |
| `approved-changes.txt` | a person, in the pull request that needs it | Each accepted difference from the two frozen files, as one exact fact. |

## Commands

- `./gradlew apiCheck` is blocking in CI. It fails if the current API of either flavor differs
  from `logback-android.api` (**drift**), or if it no longer matches the frozen files except as
  `approved-changes.txt` allows (**broken reference**). Both are reported separately; the
  second cannot be cleared by running `apiDump`.
- `./gradlew apiDump` rewrites `logback-android.api`, and nothing else, after checking that
  the two flavors agree. Run it when you meant to change the API (new classes and members are
  additions), and review the diff.
- `./gradlew apiSnapshot` writes candidate `pre-migration.*` files into
  `logback-android/build/api-snapshot/`. It exists so the reference can be reproduced and
  compared with `cmp`; it never writes into this directory.

The frozen files are never edited. CI fails a pull request that changes or deletes either
(`scripts/check-frozen-api.sh`, against the base branch), so a difference from them can only be
accepted where it shows: as a line in `approved-changes.txt`.

## What the frozen comparison checks

For every class in `pre-migration.api`, in each flavor (class by class: a member line such as
`public fun stop ()V` does not name its class and appears in dozens of them):

- the class still exists, with the same modifiers (which include `interface` and `annotation`, so an interface that
  becomes a class is an `access` change) and the same set of
  supertypes (superclass and interfaces);
- every member still exists with the same modifiers;
- the same generic `Signature` of the class and of each member (a Kotlin `List<Marker>`
  parameter compiles to `List<? extends Marker>`, which the erased dump cannot show);
- the same checked and unchecked `throws` clause;
- the same constant value of each constant field (`ConstantValue`; a `@JvmField val` where a
  `const val` was needed shows up here);
- the same `ACC_VARARGS` flag;
- no parameter has **become** not-null (`org.jetbrains.annotations.NotNull`,
  `androidx.annotation.NonNull` or `javax.annotation.Nonnull`; the 0-based index is what is
  compared). A parameter that stops being not-null is not a break. The one exemption is the
  last parameter of a method that was varargs and still is, because Kotlin cannot make a
  vararg array nullable. Eleven parameters of the Android layer, which was already Kotlin, are
  not-null in the frozen file, which is why the rule is "became not-null".

New classes and members are not violations of the frozen files; they surface as drift against
`logback-android.api`.

**One built-in normalization**: a method that was `static` and is now `static final` is the
same method (a `@JvmStatic` bridge in a companion is final, so every converted static method
would otherwise need an approval). Anything else needs an approval.

## approved-changes.txt

One line per accepted difference, naming exactly one fact:

    <internal class name> | <name><descriptor> or header | <fact>: <old> -> <new> | <reason>

`apiCheck` prints the line for each difference it finds (`<reason>` to be filled in). Facts
are `access`, `supertypes`, `member` (present -> removed), `class` (present -> removed),
`signature`, `exceptions`, `constant`, `varargs` and `not-null parameter <index>`; a fact that
is absent reads `(none)`. Approving one fact of a member does not approve another, nor its later
removal. A line that matches no difference that still occurs fails the check, so approvals
cannot pile up as blanket permissions: delete the line when the change is reverted.

## Re-verifying the check after anyone changes it

Each of these edits goes in a throwaway working tree. After each one, run `./gradlew apiCheck`;
for the first group, run `./gradlew apiDump` and then `apiCheck` again. Revert the edit when done.

Must fail, and must still fail after `apiDump` (the frozen reference is broken):

1. delete a public method that other classes also declare, e.g. `stop()` in
   `SiftingAppenderBase`;
2. make a public class `final`, e.g. `BasicConfigurator`;
3. remove a `throws` clause, e.g. `ContextBase.setName`;
4. change a generic parameter, e.g. `List<String>` to `List<? extends String>` in the
   `HardenedObjectInputStream` constructor (the erased dump does not change at all);
5. change a public constant's value, e.g. `ClassicConstants.MAX_DOTS`;
6. turn a varargs parameter into an array, e.g. `StringCollectionUtil.retainMatching`;
7. annotate a parameter of a public Java method `@org.jetbrains.annotations.NotNull`, or drop
   the `?` from a parameter of a public Kotlin method (`SQLiteAppender.getDatabaseFile`);
8. change a public Kotlin signature, e.g. add a parameter to `SQLiteAppender.getDatabaseFile`
   (the old signature is reported as a removed member).

Must fail, and pass after `apiDump` (an addition is only drift):

9. add a public class.

Must pass:

10. edit the body of a private method;
11. make a Java `static` method `static final`, then run `apiDump`;
12. any of 1 to 8 once its exact line is in `approved-changes.txt`; and it must fail again,
    naming the line as stale, when the line is left behind after the edit is reverted. Approving
    `constant: 16 -> 17` must not approve `constant: 16 -> 18`.
