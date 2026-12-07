package app.kinostash.rust

import android.Manifest
import android.app.NativeActivity
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup

/** The whole app runs in libkinostash_app.so (Rust: the Slint UI and the core). */
class MainActivity : NativeActivity() {
    // A link opened while the app runs (singleTask): the Rust side picks it up (Bridge.takeLink).
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Java-side crashes go to the same report file as Rust panics (shown on the next start).
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val sw = java.io.StringWriter()
                error.printStackTrace(java.io.PrintWriter(sw))
                java.io.File(filesDir, "last_crash.txt").writeText(
                    "Kinostash ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nThread: ${thread.name}\n\n$sw",
                )
            }
            previous?.uncaughtException(thread, error)
        }
        super.onCreate(savedInstanceState)
        // Video: mpv draws into this surface, behind the (see-through while playing) UI.
        window.setFormat(PixelFormat.TRANSLUCENT)
        val video = SurfaceView(this)
        video.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) { Bridge.videoSurface = holder.surface }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                // Rotated or resized: mpv draws at the new size.
                runCatching { Native.videoSurfaceChanged(width, height) }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // mpv must let go of the surface before it goes away.
                runCatching { Native.videoSurfaceGone() }
                Bridge.videoSurface = null
            }
        })
        addContentView(video, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The Kotlin app's background jobs (their classes are gone): this app's job replaces them.
        androidx.work.WorkManager.getInstance(applicationContext).apply {
            cancelUniqueWork("episode-notifier")
            cancelUniqueWork("app-update-check")
        }
        BackgroundWorker.schedule(applicationContext)
        // Download progress, finished downloads, new episodes and updates are notifications.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }
}
