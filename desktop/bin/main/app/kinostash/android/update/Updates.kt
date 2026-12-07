package app.kinostash.android.update

import kotlinx.coroutines.flow.StateFlow
import java.io.File

data class AppRelease(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val sha256: String?,
    val sizeBytes: Long,
    val pageUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val release: AppRelease) : UpdateState
    data class Downloading(val release: AppRelease, val progress: Float) : UpdateState
    /** Downloaded and verified in the background; installing is one tap. */
    data class ReadyToInstall(val release: AppRelease, val file: File, val note: String? = null) : UpdateState
    /** Handed to the system installer; the downloaded file stays cached so it can be installed again. */
    data class Installing(val release: AppRelease, val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}


/** In-app updates from GitHub Releases; each platform installs its own package type. */
interface AppUpdates {
    val state: StateFlow<UpdateState>
    /** When the app last looked for an update (0 = never). */
    val lastCheck: StateFlow<Long>
    suspend fun check(quiet: Boolean = false): AppRelease?
    suspend fun downloadAndInstall(rel: AppRelease)
    suspend fun installPrepared(ready: UpdateState.ReadyToInstall)
    suspend fun reinstall(installing: UpdateState.Installing)
    /** Re-plan background update checks after the settings changed. */
    fun reschedule()

    companion object {
        /** "0.10.1" > "0.9.3"; ignores pre-release suffixes after '-'. */
        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val a = parts(candidate); val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}

/** This project's GitHub repository (releases, source). */
const val UPDATE_REPO = "969Furqan/kinostash"
