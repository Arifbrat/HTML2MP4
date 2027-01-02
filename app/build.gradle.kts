plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ciRunNumber = providers.environmentVariable("GITHUB_RUN_NUMBER")
    .orNull
    ?.toIntOrNull()
    ?.coerceAtLeast(1)
    ?: 1

val releaseKeyStorePath = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull

if (releaseKeyStorePath.isNullOrBlank()) {
    logger.warn("ANDROID_KEYSTORE_PATH boşdur: release variantı imzalanmayacaq. Daimi imzalı APK üçün bütün ANDROID_KEYSTORE_* dəyişənlərini konfiqurasiya edin.")
}

android {
    namespace = "com.nova.html2mp4"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.nova.tiktoklivecompanion"
        minSdk = 29
        targetSdk = 35
        versionCode = ciRunNumber
        versionName = "1.0.$ciRunNumber"
    }

    signingConfigs {
        create("release") {
            if (!releaseKeyStorePath.isNullOrBlank()) {
                storeFile = file(releaseKeyStorePath)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        getByName("release") {
            // R8 remains disabled; see docs/RELEASE_R8_CHECKLIST.md. Do not enable until every checklist item is verified.
            isMinifyEnabled = false
            if (!releaseKeyStorePath.isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
    implementation("com.github.jwdeveloper.TikTok-Live-Java:Client:1.13.1-Release")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
}
