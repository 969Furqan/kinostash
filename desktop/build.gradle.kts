import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17); optIn.add("androidx.compose.foundation.layout.ExperimentalLayoutApi") } }

// Code shared with the Android app.
sourceSets.main { kotlin.srcDir("../shared/src/main/kotlin") }
sourceSets.test { kotlin.srcDir("../shared/src/testFixtures/kotlin") }

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")
    implementation("uk.co.caprica:vlcj:4.8.3")
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.desktop.uiTestJUnit4)
}

val appVersion = rootProject.file("VERSION").readText().trim()

compose.desktop {
    application {
        mainClass = "app.kinostash.desktop.MainKt"
        // Release packages are shrunk with ProGuard (unused classes removed; nothing renamed).
        buildTypes.release.proguard {
            version.set("7.6.1")
            isEnabled.set(true)
            obfuscate.set(false)
            optimize.set(false)
            configurationFiles.from(project.file("proguard-rules.pro"))
        }
        jvmArgs += listOf("-Dkinostash.version=$appVersion", "-Xmx1g")
        // The app's classes, prepared for a quick start (see ClassArchive): in the folder with its jars, a file for each version.
        if (gradle.startParameter.taskNames.any { "package" in it.lowercase() || "distributable" in it.lowercase() }) {
            // (A backslash would get lost on the way into the launcher's settings.)
            val archive = "\$APPDIR/classes-$appVersion.jsa"
            jvmArgs += listOf("-XX:SharedArchiveFile=$archive", "-Dkinostash.classes=$archive")
        }
        (project.findProperty("runArgs") as String?)?.let { args(it) }
        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "Kinostash"
            // (What Windows calls the program: who a notification is from, in the Task Manager, in "Open with".)
            description = "Kinostash"
            vendor = "Furqan Azhar"
            copyright = "© 2026 Furqan Azhar. MIT licence."
            licenseFile.set(rootProject.file("LICENSE"))
            // Installers need a version >= 1.0.0: 0.x.y is packaged as 1.x.y (always increasing).
            // (major+1).minor.patch: 0.x already installed as 1.x, so 1.0.0 must be 2.0.0 to upgrade (shared VersionCodes.windows).
            packageVersion = appVersion.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }.let { p -> "${p.getOrElse(0) { 0 } + 1}.${p.getOrElse(1) { 0 }}.${p.getOrElse(2) { 0 }}" }
            // Bundled extras (e.g. libVLC on Windows), placed in <resources>/<os>/ by CI.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules("java.net.http", "jdk.unsupported", "java.naming", "java.sql")
            windows {
                upgradeUuid = "6f0b8a3e-2c7d-4b5e-9a41-5c3f1d2e8b77"
                iconFile.set(project.file("icons/kinostash.ico"))
                menu = true
                menuGroup = "Kinostash"
                shortcut = true
                perUserInstall = true
                dirChooser = true
            }
        }
    }
}

// Failed tests show their full message and stack in the build log (CI keeps no test reports).
tasks.withType<Test>().configureEach {
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; events("failed"); showStandardStreams = false }
    // Our decoders, built for this computer (decoders/build.sh): known from the start, as whoever asks first decides whether they're there.
    System.getenv("KS_DECODERS")?.let { systemProperty("kinostash.decoders", it) }
}
