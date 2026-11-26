/*
 * The client library: find ExecuServe on the phone, ask it to start, and call it.
 *
 * OkHttp for the transport (internal: it does not appear in the API) and kotlinx.serialization
 * for JSON. No OpenAI SDK: an app that already uses one only needs
 * [ExecuServeClient.openAiBaseUrl] and its key.
 */
import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
}

android {
    namespace = "org.experimentalmachines.execuserve.client"
    compileSdk = 36

    defaultConfig {
        // ExecuServe itself requires Android 12.
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions.unitTests.isReturnDefaultValues = true
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        explicitApi()
    }
}

dependencies {
    // Both are in the public API: Flow and suspend functions, and StartExecuServe extends
    // AndroidX's ActivityResultContract. JSON stays internal.
    api(libs.kotlinx.coroutines.core)
    api(libs.androidx.activity)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}

mavenPublishing {
    configure(AndroidSingleVariantLibrary(
        variant = "release",
        sourcesJar = SourcesJar.Sources(),
        javadocJar = JavadocJar.None(),
    ))
    coordinates(
        providers.gradleProperty("GROUP").get(),
        "execuserve-client",
        providers.gradleProperty("VERSION_NAME").get(),
    )
    publishToMavenCentral()
    // Local publication checks can opt out; Central releases are signed by default.
    if (providers.gradleProperty("signAllPublications").orElse("true").get().toBoolean()) {
        signAllPublications()
    }
    pom {
        name.set("ExecuServe client for Android")
        description.set("Call the on-device ExecuServe model server from another Android app.")
        inceptionYear.set("2026")
        url.set("https://github.com/ExperimentalMachines/execuserve-client")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("ExperimentalMachines")
                name.set("Experimental Machines")
                url.set("https://github.com/ExperimentalMachines")
            }
        }
        scm {
            url.set("https://github.com/ExperimentalMachines/execuserve-client")
            connection.set("scm:git:https://github.com/ExperimentalMachines/execuserve-client.git")
            developerConnection.set("scm:git:ssh://git@github.com/ExperimentalMachines/execuserve-client.git")
        }
    }
}

// Central permits a documentation JAR containing the integration guide instead of generated
// Javadoc. Publish useful instructions and a license, rather than an empty placeholder.
val documentationJar = tasks.register<Jar>("documentationJar") {
    archiveClassifier.set("javadoc")
    from(rootProject.file("README.md"), rootProject.file("LICENSE"))
    from(rootProject.file("docs/testing.md")) { into("docs") }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifact(documentationJar)
    }
    repositories {
        maven {
            name = "ReleaseCheck"
            url = uri(rootProject.layout.buildDirectory.dir("release-repository"))
        }
    }
}
