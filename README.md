# logback-android [![GitHub release](https://img.shields.io/github/release/tony19/logback-android.svg?maxAge=2592000)](https://github.com/tony19/logback-android/releases/) <a href="https://android-arsenal.com/api?level=21"><img alt="API" src="https://img.shields.io/badge/API-21%2B-brightgreen.svg?style=flat"/></a> [![Build](https://github.com/tony19/logback-android/actions/workflows/build.yml/badge.svg?branch=main)](https://github.com/tony19/logback-android/actions/workflows/build.yml) [![CodeQL](https://github.com/tony19/logback-android/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/tony19/logback-android/actions/workflows/codeql.yml)

## Overview

`logback-android` is a lite version of [`logback`](http://logback.qos.ch) that runs on Android. This library provides a highly configurable logging framework for Android apps, supporting multiple log destinations simultaneously:

 * files
 * SQLite databases
 * logcat
 * sockets
 * syslog
 * email

See [Wiki](https://github.com/tony19/logback-android/wiki) for documentation.

*For `logback-android@1.x`, see the [`1.x` branch](https://github.com/tony19/logback-android/tree/1.x).*

## JDK-specific builds

`logback-android` is published as JDK-specific artifacts instead of a single lowest-common-denominator build:

| Artifact | Bytecode | minSdk |
|---|---|---|
| `com.github.tony19:logback-android` | Java 11 | 26 (Android 8.0) |
| `com.github.tony19:logback-android-jdk8` | Java 8 | 21 (Android 5.0) |

Use `logback-android` unless your app must support devices older than Android 8.0, in which case use `logback-android-jdk8`.

## Quick Start

1. Create a new "Basic Activity" app in [Android Studio](http://developer.android.com/sdk/index.html).
2. In `app/build.gradle`, add the following dependencies:

    ```groovy
    dependencies {
      implementation 'org.slf4j:slf4j-api:2.0.7'
      implementation 'com.github.tony19:logback-android:4.0.0'
    }
    ```

   If using `logback-android` in unit tests, **either** [use Robolectric](https://github.com/tony19/logback-android/issues/151#issuecomment-466276739), **or** use this config instead:

    ```groovy
    dependencies {
      implementation 'org.slf4j:slf4j-api:2.0.7'
      implementation 'com.github.tony19:logback-android:4.0.0'
      testImplementation 'ch.qos.logback:logback-classic:1.2.11'
    }

    configurations.testImplementation {
      exclude module: 'logback-android'
    }
    ```

3. Create `app/src/main/assets/logback.xml` containing:

    ```xml
    <configuration
      xmlns="https://tony19.github.io/logback-android/xml"
      xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
      xsi:schemaLocation="https://tony19.github.io/logback-android/xml https://cdn.jsdelivr.net/gh/tony19/logback-android/logback.xsd"
    >
      <appender name="logcat" class="ch.qos.logback.classic.android.LogcatAppender">
        <tagEncoder>
          <pattern>%logger{12}</pattern>
        </tagEncoder>
        <encoder>
          <pattern>[%-20thread] %msg</pattern>
        </encoder>
      </appender>

      <root level="DEBUG">
        <appender-ref ref="logcat" />
      </root>
    </configuration>
    ```

4. In `MainActivity.java`, add the following imports:

    ```java
    import org.slf4j.Logger;
    import org.slf4j.LoggerFactory;
    ```

5. ...and modify `onOptionsItemSelected()` to log "hello world":

    ```java
    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        Logger log = LoggerFactory.getLogger(MainActivity.class);
        log.info("hello world");
        // ...
    }
    ```

6. Build and start the app.
7. Open logcat for your device (via the _Android Monitor_ tab in Android Studio).
8. Click the app menu, and select the menu-option. You should see "hello world" in logcat.

## Providing Android context externally

In order to support various [special properties](https://github.com/tony19/logback-android/wiki#special-properties-for-xml-config) the code requires
access to an Android [Context](https://developer.android.com/reference/android/content/Context) instance. By default, the framework uses a workaround based
on reflection that seems to work for the time being. However, in view of Google's [restrictions on non-SDK interfaces](https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces)
this code might not work anymore. Therefore, the framework provides a special API that enables the application to provide an Android context instance that
will be used instead of the workaround. **Note:** the context instance must be provided *before* it is needed by the framework, so the best place for it
would be in the application's *onCreate* callback:

```java
public class MyApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();

        // Assuming no logging occurs before this
        AndroidContextUtil.setApplicationContext(this);
    }
}
```

If an earlier initialization is required, then one might consider overriding `attachBaseContext`, although at this stage the context instance might not be
fully initialized. This might be good enough though if by the time the context is used by the framework it becomes fully initialized.

```java
public class MyApplication extends Application {

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        AndroidContextUtil.setApplicationContext(base);
    }
}
```

*Note:* despite the fact that the method is called `setApplicationContext` - the user may use *any* `ContextWrapper` component (*Application, Activity, Service*) - the
framework will actually use the ["pure" application context](https://developer.android.com/reference/android/content/Context#getApplicationContext()).


## Download

_Gradle_ **release**

```groovy
dependencies {
  implementation 'org.slf4j:slf4j-api:2.0.7'
  implementation 'com.github.tony19:logback-android:4.0.0'
}
```

_Gradle_ **snapshot (unstable)**

```groovy
repositories {
  maven { url 'https://central.sonatype.com/repository/maven-snapshots/' }
}

dependencies {
  implementation 'org.slf4j:slf4j-api:2.0.7'
  implementation 'com.github.tony19:logback-android:4.0.0-SNAPSHOT'
}
```

## Build

Use these commands to create the AAR:

    git clone git://github.com/tony19/logback-android.git
    cd logback-android
    scripts/makejar.sh

The file is output to:

```sh
./build/logback-android-4.0.0-debug.aar
```

## Release

Releases are published to Maven Central with [JReleaser](https://jreleaser.org) by the [Release workflow](.github/workflows/release.yml) when a `v_<version>` tag is pushed. The workflow stages both artifacts with `./gradlew publish`, then `./gradlew jreleaserFullRelease` signs them, deploys them through the Central Portal and drafts the GitHub release with a changelog and the AARs ([`gradle/jreleaser.gradle`](gradle/jreleaser.gradle)). `scripts/release.sh` opens the PRs and pushes the tag; it needs `git` and the GitHub CLI (`gh`), but no signing key or Central Portal token.

1. **One-time setup:** in the repository's Settings > Environments, create an environment named `central`, add yourself as a required reviewer, and limit its deployment branches and tags to the tag pattern `v_*`. Add these secrets, either as repository secrets or to that environment:

   | Secret | Value |
   |---|---|
   | `JRELEASER_MAVENCENTRAL_USERNAME`, `JRELEASER_MAVENCENTRAL_PASSWORD` | a Central Portal user token (https://central.sonatype.com/account > Generate User Token) |
   | `JRELEASER_GPG_PUBLIC_KEY` | output of `gpg --armor --export <KEY_ID>` |
   | `JRELEASER_GPG_SECRET_KEY` | output of `gpg --armor --export-secret-keys <KEY_ID>` |
   | `JRELEASER_GPG_PASSPHRASE` | the key's passphrase (can be empty) |

   The public key must be on a keyserver (e.g. `gpg --keyserver keys.openpgp.org --send-keys <KEY_ID>`) so Maven Central can verify the signatures.

2. On an up-to-date `main`, open the release PR. It sets the release version (the current version without `-SNAPSHOT`, or the one given, e.g. `prepare 4.0.0`) in `gradle.properties` and this README:

   ```sh
   scripts/release.sh prepare
   ```

3. When the release PR is merged, tag it:

   ```sh
   git pull && scripts/release.sh tag
   ```

   This pushes `v_<version>`, which starts the Release workflow, and opens a PR that sets the next `-SNAPSHOT` version.

4. Approve the workflow's deployment to the `central` environment. It checks the tag matches `VERSION_NAME` and is on `main`, publishes both artifacts, and drafts the GitHub release.
5. Add the release notes to the draft release and publish it, then merge the `-SNAPSHOT` PR.
6. Confirm the artifacts appear in https://repo1.maven.org/maven2/com/github/tony19/logback-android/4.0.0/.

Both commands accept `DRY_RUN=1` to print the commit, push, tag and PR steps instead of running them.

To release from your own machine instead, export the same `JRELEASER_*` variables plus `JRELEASER_GITHUB_TOKEN` (a token that can create releases) and run, on the tagged release commit:

```sh
./gradlew --no-configuration-cache publish
./gradlew --no-configuration-cache jreleaserFullRelease
```

Add `--dryrun` to the second command to sign and build the bundle and changelog without uploading or releasing anything.
