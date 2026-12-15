# First measurement

Informational: nothing reads this file. It records what the check printed the
first time it ran, with the toolchain that produced it, so that a later
change in the numbers can be told apart from a change in the tools.

Reference and current were the same library sources (`5eec283b6`), so growth
is 0.0%. Sizes are uncompressed DEX bytes of the minified release APK.

| jdk | without library | added by current | added by reference | growth |
|---|---:|---:|---:|---:|
| jdk11 | 1,036 | 452,532 | 452,532 | +0.0% |
| jdk8 | 1,036 | 454,004 | 454,004 | +0.0% |

Toolchain: Android Gradle plugin 9.2.1, R8 9.2.14 (as recorded in
`mapping.txt`), Kotlin Gradle plugin 2.4.21, `kotlin-stdlib` 2.3.21,
`slf4j-api` 2.0.7, build-tools 35.0.0, JDK 17, Gradle wrapper version of the
repository. The library keeps all of `ch.qos.logback.**` through its consumer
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
