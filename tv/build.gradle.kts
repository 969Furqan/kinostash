plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun propOrEnv(name: String): String? =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: System.getenv(name)?.takeIf { it.isNotBlank() }

/*
 * Kinostash for Android TV. It is built from the same code as the phone app (shared/ and the phone's
 * Android code: platform, streaming server, player engine, updater) plus its own remote-control
 * screens in src/. Only what the TV screens use ends up in the APK: release builds are shrunk, and
 * there are no downloads.
 */
android {
    // The phone's Android code is compiled in as is, so it keeps its package for R and BuildConfig.
    namespace = "app.kinostash.android"
    sourceSets["main"].java.srcDirs("../shared/src/main/kotlin", "../app/src/main/java", "src/main/kotlin")
    sourceSets["main"].res.srcDirs("../app/src/main/res", "src/main/res")
    sourceSets["test"].java.srcDirs("../shared/src/testFixtures/kotlin", "../shared/src/testFixtures/android")
    sourceSets["test"].resources.srcDir("../app/src/test/resources")
    // Node's launcher, libc++ and what draws subtitles (in git), and nodejs-mobile's libnode.so and libass (fetched by the phone build).
    // (In src/main/jniLibs: the decoders for sound a TV has none for.)
    sourceSets["main"].jniLibs.srcDirs("../app/src/main/jniLibs", "../app/build/generated/nodejs-mobile/jniLibs", "../app/build/generated/libass/jniLibs")
    compileSdk = 35

    defaultConfig {
        applicationId = "app.kinostash.tv"
        minSdk = 28
        targetSdk = 35
        // Same version and version code rule as the phone app (VERSION at the repo root).
        val vName = propOrEnv("VERSION_NAME") ?: rootProject.file("VERSION").readText().trim()
        val vParts = vName.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        versionName = vName
        versionCode = propOrEnv("VERSION_CODE")?.toIntOrNull() ?: (vParts[0] * 1_000_000 + minOf(vParts[1], 999) * 1_000 + minOf(vParts[2], 999))
        buildConfigField("String", "UPDATE_REPO", "\"${propOrEnv("UPDATE_REPO") ?: "969Furqan/kinostash"}\"")
        // TV releases are kinostash-tv-<version>-arm64.apk / -arm32.apk (see AppUpdater).
        buildConfigField("String", "APK_PREFIX", "\"kinostash-tv-\"")
        buildConfigField("boolean", "IS_TV", "true")
    }

    val keystorePath = propOrEnv("KINOSTASH_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = propOrEnv("KINOSTASH_KEYSTORE_PASSWORD")
                keyAlias = propOrEnv("KINOSTASH_KEY_ALIAS")
                keyPassword = propOrEnv("KINOSTASH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Lightweight: unused code (the phone's screens, downloads, unused icons) and resources are removed.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    // One APK per CPU type, no universal one: each carries a single copy of Node.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17"; freeCompilerArgs += listOf("-opt-in=androidx.compose.foundation.layout.ExperimentalLayoutApi", "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi", "-opt-in=androidx.compose.ui.ExperimentalComposeUiApi") }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        // Node's launcher is run as a process, which Android only allows from the native library directory.
        jniLibs.useLegacyPackaging = true
    }
    lint { checkReleaseBuilds = false }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    // The phone's code is compiled in, so the same libraries; shrinking drops what TV screens don't use.
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("com.jakewharton.timber:timber:5.0.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.media3:media3-exoplayer:1.9.3")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.3")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.3")
    implementation("androidx.media3:media3-ui:1.9.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2/")
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; events("failed") }
}

// libnode.so and libass.so come from the phone build's checksum-verified downloads.
tasks.named("preBuild") { dependsOn(":app:fetchNodejsMobile", ":app:unpackLibass") }
