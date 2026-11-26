/*
 * The client library: find ExecuServe on the phone, ask it to start, and call it.
 *
 * No HTTP library and no OpenAI SDK: HttpURLConnection and kotlinx.serialization are enough
 * for a server on 127.0.0.1, and an app that already uses an OpenAI SDK only needs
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
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.activity)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
}
