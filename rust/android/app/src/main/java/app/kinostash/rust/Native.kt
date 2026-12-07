package app.kinostash.rust

import android.content.Context

/** Calls into the Rust library outside the activity (see rust/app/src/android.rs). */
object Native {
    init {
        System.loadLibrary("kinostash_app")
    }

    /** New episodes and app updates since the last check: a JSON array of notifications. */
    @JvmStatic external fun backgroundCheck(context: Context): String

    /** The video surface is going away: mpv stops drawing into it (returns when it has). */
    @JvmStatic external fun videoSurfaceGone()

    /** The video surface has a new size (rotation). */
    @JvmStatic external fun videoSurfaceChanged(width: Int, height: Int)
}
