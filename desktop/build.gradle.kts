import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { jvmToolchain(21) }

// Code shared with the Android app.
sourceSets.main { kotlin.srcDir("../shared/src/main/kotlin") }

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
}

compose.desktop {
    application {
        mainClass = "app.kinostash.desktop.MainKt"
        (project.findProperty("runArgs") as String?)?.let { args(it) }
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb, TargetFormat.Rpm)
            packageName = "Kinostash"
            packageVersion = rootProject.file("VERSION").readText().trim().substringBefore('-').let { if (it.startsWith("0.")) "1." + it.removePrefix("0.") else it }
        }
    }
}
