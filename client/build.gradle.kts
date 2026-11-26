/*
 * The client library: find ExecuServe on the phone, ask it to start, and call it.
 *
 * OkHttp for the transport (internal: it does not appear in the API) and kotlinx.serialization
 * for JSON. No OpenAI SDK: an app that already uses one only needs
 * [ExecuServeClient.openAiBaseUrl] and its key.
 */
plugins {
    alias(libs.plugins.android.library)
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
