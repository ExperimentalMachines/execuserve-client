# Publishing

Target: `org.experimentalmachines:execuserve-client:0.1.0` on Maven Central.

**Status: release preparation; not yet published.** Namespace verification must be complete
before Central can accept this release.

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

The Central account must own the verified `org.experimentalmachines` namespace. Its user
token and signing key are read from `~/.gradle/gradle.properties` or Gradle environment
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
