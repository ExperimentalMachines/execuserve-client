# Publishing

Coordinates: `org.experimentalmachines:execuserve-client:0.1.1` on Maven Central (0.1.0 before it).

**Status: published.** The signed `0.1.1` release passed Central validation and resolves from
Maven Central. The README contains the dependency to use in Android apps.

## Check the package locally

```sh
./gradlew :client:publishAllPublicationsToReleaseCheckRepository -PsignAllPublications=false
./gradlew :consumer-check:clean :consumer-check:compileDebugKotlin -PusePublishedClient=true
```

This builds the release AAR, Kotlin sources, documentation JAR, POM and Gradle metadata under
`build/release-repository/`, then compiles a consumer against that package. The POM keeps
AndroidX Activity and coroutines on the public compile classpath; OkHttp and serialization
remain runtime dependencies. The documentation JAR includes the integration guide rather
than generated API HTML.

## Publish

For the next release, update `VERSION_NAME` in `gradle.properties`. Published versions cannot
be replaced. The Central account must own the verified `org.experimentalmachines` namespace.
Its user token and signing key are read from `~/.gradle/gradle.properties` or Gradle environment
properties; they do not belong in this repository.

```sh
./gradlew :client:publishAndReleaseToMavenCentral
```

Signing is enabled by default. Use `-PsignAllPublications=false` only for local package checks.
Verify the released coordinates resolve from Central before changing the README to the
Maven dependency or creating the release tag.

## Release signing key

Fingerprint: `AE6C01A1F13263B3BCAB3AB02003CDC900B04B7F`.

The [public key](keys/execuserve-release.asc) identifies Experimental Machines. The protected
private key and its passphrase stay outside the checkout. Back them up securely for future
releases.

References: [Central requirements](https://central.sonatype.org/publish/requirements/),
[namespace verification](https://central.sonatype.org/register/namespace/),
[Gradle publishing plugin](https://vanniktech.github.io/gradle-maven-publish-plugin/central/).

## 0.1.1 verification

The AAR downloaded from Maven Central is byte for byte the release build, and its PGP signature
verifies with the release key. Every public JVM signature of 0.1.0 is still in 0.1.1, so apps
built against 0.1.0 run unchanged; Local Chat built with 0.1.1 from Central passed its emulator
checkpoints ([results](results/2026-11-27-client-0.1.1.md)).

[Maven Central](https://central.sonatype.com/artifact/org.experimentalmachines/execuserve-client/0.1.1) ·
[GitHub release and signed downloads](https://github.com/ExperimentalMachines/execuserve-client/releases/tag/v0.1.1).

## 0.1.0 verification

The public AAR, sources, documentation JAR and POM downloaded from Maven Central match the
locally checked artifacts. The downloaded AAR's PGP signature verifies with the release key.
A separate Android consumer compiled the public API using only `google()` and `mavenCentral()`
(AGP 9.3.1, compile SDK 36, JDK 17), with no project dependency or local Maven repository.

[Maven Central](https://central.sonatype.com/artifact/org.experimentalmachines/execuserve-client/0.1.0) ·
[GitHub release and signed downloads](https://github.com/ExperimentalMachines/execuserve-client/releases/tag/v0.1.0).
