/*
 * Compiles only. A module that depends on :client and nothing else, and uses its public API
 * the way an app does: if a type in that API comes from a dependency :client declares as
 * `implementation` instead of `api`, this stops compiling.
 */
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.experimentalmachines.execuserve.consumercheck"
    compileSdk = 36
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    if (providers.gradleProperty("usePublishedClient").orNull == "true") {
        implementation("${providers.gradleProperty("GROUP").get()}:execuserve-client:${providers.gradleProperty("VERSION_NAME").get()}")
    } else {
        implementation(project(":client"))
    }
}
