package app.kinostash.rust

import android.content.Context

/** Calls into the Rust library outside the activity (see rust/app/src/android.rs). */
object Native {
    init {
        System.loadLibrary("kinostash_app")
    }

    /** New episodes and app updates since the last check: a JSON array of notifications. */
    @JvmStatic external fun backgroundCheck(context: Context): String
}
