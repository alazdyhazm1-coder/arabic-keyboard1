plugins {
    id("com.android.application")
}

// CI supplies a monotonically increasing version code and the persistent signing
// keystore through environment variables. Local builds retain a harmless fallback.
val appVersionCode = providers.environmentVariable("APP_VERSION_CODE").orNull?.let { raw ->
    raw.toIntOrNull() ?: error("APP_VERSION_CODE must be a positive integer")
} ?: 100000
val appVersionName = providers.environmentVariable("APP_VERSION_NAME").orNull ?: "0.1.0-local"
require(appVersionCode in 1..2_100_000_000) { "APP_VERSION_CODE is outside Android's supported range" }

val signingStorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
val signingStorePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
val signingKeyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
val signingInputs = listOf(signingStorePath, signingStorePassword, signingKeyAlias)
val hasAnySigningInput = signingInputs.any { !it.isNullOrBlank() }
val hasAllSigningInputs = signingInputs.all { !it.isNullOrBlank() }
check(!hasAnySigningInput || hasAllSigningInputs) {
    "Persistent APK signing is only partially configured. Set ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, and ANDROID_KEY_ALIAS together."
}
val persistentKeystoreFile = signingStorePath?.let { file(it) }
if (hasAllSigningInputs) {
    check(persistentKeystoreFile?.isFile == true) { "Persistent APK signing keystore does not exist at ANDROID_KEYSTORE_PATH" }
}

android {
    namespace = "com.arabicsmart.keyboard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.arabicsmart.keyboard"
        minSdk = 29
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasAllSigningInputs) {
            create("persistent") {
                storeFile = persistentKeystoreFile
                storeType = "JKS"
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                // The key-generation script instructs using the same password for
                // the JKS store and key, so only one password secret is required.
                keyPassword = signingStorePassword
            }
        }
    }

    buildTypes {
        // The permanent signing identity is applied to the distributable debug APK
        // only when the dedicated CI signing job supplies all three signing inputs.
        // Ordinary debug builds and instrumentation tests retain the default debug key.
        getByName("debug") {
            if (hasAllSigningInputs) {
                signingConfig = signingConfigs.getByName("persistent")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    testImplementation("junit:junit:4.13.2")

    // اختبارات Android Keystore الفعلية (8.2-A2، قرار D5): الحد الأدنى فقط.
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("org.jetbrains.kotlin:kotlin-stdlib:2.5.0")
}
