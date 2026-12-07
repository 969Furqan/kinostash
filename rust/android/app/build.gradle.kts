import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun propOrEnv(name: String): String? =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: System.getenv(name)?.takeIf { it.isNotBlank() }

// Repository root (rust/android/app → ../../..).
val repoRoot: File = rootProject.projectDir.parentFile.parentFile
// ABIs to build. CI and releases: phones (arm64, armv7). Add x86_64 for an emulator with
// -PrustAbis=arm64-v8a,armeabi-v7a,x86_64.
val abis: List<String> = (propOrEnv("rustAbis") ?: "arm64-v8a,armeabi-v7a").split(',').map { it.trim() }

android {
    namespace = "app.kinostash.rust"
    compileSdk = 35
    ndkVersion = "29.0.14206865"

    defaultConfig {
        // The same app as the Kotlin one, so it updates it in place and keeps its data.
        applicationId = "app.kinostash.android"
        minSdk = 28
        targetSdk = 35
        val vName = propOrEnv("VERSION_NAME") ?: File(repoRoot, "VERSION").readText().trim()
        val vParts = vName.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0, 0)
        versionName = vName
        versionCode = propOrEnv("VERSION_CODE")?.toIntOrNull() ?: (vParts[0] * 10000 + vParts[1] * 100 + vParts[2])
        ndk { abiFilters += abis }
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
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*abis.toTypedArray())
            isUniversalApk = true
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    packaging {
        // The Node launcher runs from the native library folder, so libraries stay uncompressed on disk.
        jniLibs.useLegacyPackaging = true
        // libmpv's AAR and the Node launcher both bring libc++.
        jniLibs.pickFirsts += "**/libc++_shared.so"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime:2.10.0")
    // libmpv with FFmpeg for Android (GPL-3.0-or-later), loaded by the Rust player with dlopen.
    // 0.5.1: later releases need compileSdk 36+ (a newer Android Gradle plugin).
    implementation("dev.jdtech.mpv:libmpv:0.5.1")
}

// ---------------------------------------------------------------------------------------------
// The Rust library (UI and core), built with cargo-ndk for each ABI.
// ---------------------------------------------------------------------------------------------
val rustJniDir = layout.buildDirectory.dir("generated/rust/jniLibs")
val cargoBuild = tasks.register<Exec>("cargoBuild") {
    val release = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
    workingDir = File(repoRoot, "rust")
    val sdk = android.sdkDirectory
    environment("ANDROID_HOME", sdk.path)
    environment("ANDROID_SDK_ROOT", sdk.path)
    environment("ANDROID_NDK_HOME", File(sdk, "ndk/29.0.14206865").path)
    environment("ANDROID_JAR", File(sdk, "platforms/android-35/android.jar").path)
    val args = mutableListOf("cargo", "ndk", "--platform", "28")
    abis.forEach { args += listOf("-t", it) }
    args += listOf("-o", rustJniDir.get().asFile.path, "build", "-p", "kinostash-app", "--lib")
    if (release) args += "--release"
    commandLine(args)
}
android.sourceSets.getByName("main").jniLibs.srcDir(rustJniDir.get().asFile)

// Licences shipped in the APK (assets/licenses/), also shown from Settings → About.
val licensesDir = layout.buildDirectory.dir("generated/licenses")
val copyLicenses = tasks.register<Copy>("copyLicenses") {
    from(File(repoRoot, "rust/COPYING-GPL-3.0.txt"), File(repoRoot, "THIRD_PARTY_NOTICES.md"), File(repoRoot, "rust/THIRD_PARTY_CRATES.txt"))
    into(licensesDir.map { it.dir("licenses") })
}
android.sourceSets.getByName("main").assets.srcDir(licensesDir.get().asFile)
tasks.named("preBuild") { dependsOn(copyLicenses) }

// The Node launcher (libstremionode.so) built for the Kotlin app.
android.sourceSets.getByName("main").jniLibs.srcDir(File(repoRoot, "app/src/main/jniLibs"))

// ---------------------------------------------------------------------------------------------
// nodejs-mobile runtime (libnode.so, MIT) that runs Stremio's streaming server. Too large for git
// (~60 MB per ABI), so it is downloaded at build time and checksum-verified.
// ---------------------------------------------------------------------------------------------
val nodejsMobileVersion = "v18.20.4"
val nodejsMobileSha256 = "bd7321eaa1a7602fbe0bb87302df2d79d87835cf4363fbdd17c350dbb485c2af"
val nodejsMobileJniDir = layout.buildDirectory.dir("generated/nodejs-mobile/jniLibs")

val fetchNodejsMobile = tasks.register("fetchNodejsMobile") {
    val outDir = nodejsMobileJniDir.get().asFile
    val zipFile = layout.buildDirectory.file("tmp/nodejs-mobile-$nodejsMobileVersion-android.zip").get().asFile
    val url = "https://github.com/nodejs-mobile/nodejs-mobile/releases/download/$nodejsMobileVersion/nodejs-mobile-$nodejsMobileVersion-android.zip"
    val expected = nodejsMobileSha256
    val wanted = abis
    outputs.dir(outDir)
    doLast {
        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        if (!zipFile.exists() || sha256(zipFile) != expected) {
            zipFile.parentFile.mkdirs()
            URI(url).toURL().openStream().use { input -> zipFile.outputStream().use { input.copyTo(it) } }
        }
        check(sha256(zipFile) == expected) { "nodejs-mobile checksum mismatch" }
        ZipFile(zipFile).use { zip ->
            for (abi in wanted) {
                val entry = zip.getEntry("bin/$abi/libnode.so") ?: continue
                val dest = File(outDir, "$abi/libnode.so")
                dest.parentFile.mkdirs()
                zip.getInputStream(entry).use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
        }
    }
}
android.sourceSets.getByName("main").jniLibs.srcDir(nodejsMobileJniDir.get().asFile)
tasks.named("preBuild") { dependsOn(fetchNodejsMobile, cargoBuild) }
