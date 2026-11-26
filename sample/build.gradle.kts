/*
 * A minimal app that uses :client the way any app would: check for ExecuServe, ask it to
 * start, stream a reply. Its instrumented tests are the on-phone test of the library.
 */
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.experimentalmachines.execuserve.sample"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.experimentalmachines.execuserve.sample"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // openai-java (androidTest only) brings Jackson and Kotlin metadata files twice.
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":client"))
    implementation(libs.androidx.activity)
    implementation(libs.kotlinx.coroutines.android)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.openai.java)
}
