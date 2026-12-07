// The Rust app's Android shell: a NativeActivity that loads libkinostash_app.so (the Slint UI and
// the shared core), plus the few things that need Java (see Bridge.kt).
pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: Maven Central often rate-limits CI machines (HTTP 429).
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "KinostashRust"
include(":app")
