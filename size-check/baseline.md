# First measurement

Informational: nothing reads this file. It records what the check printed the
first time it ran, with the toolchain that produced it, so that a later
change in the numbers can be told apart from a change in the tools.

Reference and current were the same library sources (`5eec283b6`), so growth
is 0.0%. Sizes are uncompressed DEX bytes of the minified release APK.

Measured on a development machine with OpenJDK 21.0.13:

| jdk | without library | added by current | added by reference | growth |
|---|---:|---:|---:|---:|
| jdk11 | 1,036 | 452,532 | 452,532 | +0.0% |
| jdk8 | 1,036 | 454,004 | 454,004 | +0.0% |

Measured by CI (ubuntu-latest, Temurin 17), same sources and same reference:

| jdk | without library | added by current | added by reference | growth |
|---|---:|---:|---:|---:|
| jdk11 | 1,036 | 453,980 | 453,980 | +0.0% |
| jdk8 | 1,036 | 455,456 | 455,456 | +0.0% |

The absolute figure depends on the JDK that compiled the library: javac 17
emits four more classes into each `classes.jar` than javac 21 (483/485 against
479/481), which is the likely cause of the difference (not bisected). The gate
is unaffected, because both sides are built in the same run by the same JDK.
Compare figures only with ones from the same JDK.

Toolchain: Android Gradle plugin 9.2.1, R8 9.2.14 (as recorded in
`mapping.txt`), Kotlin Gradle plugin 2.4.21, `kotlin-stdlib` 2.3.21,
`slf4j-api` 2.0.7, build-tools 35.0.0, the repository's Gradle wrapper. The library keeps all of `ch.qos.logback.**` through its consumer
rules, so what the app adds is close to the whole library whatever R8 does
elsewhere. R8 removes most of the Kotlin standard library classes the library
references and renames the rest; see `mapping.txt`
(`size-check/build/outputs/mapping/jdk11CurrentRelease/`), where removed classes
read `R8$$REMOVED$$CLASS$$0` and survivors have short names such as `p0`. A
minified DEX therefore shows no `Lkotlin/` descriptor, which is why the check
does not look for one.

Not measured: non-DEX entries. Each APK with the library holds 55,669
uncompressed bytes of them (`kotlin/*.kotlin_builtins` and similar resources
from `kotlin-stdlib`), against 1,982 in the APK without it, in both jdk
flavors. The gate stays on DEX.
