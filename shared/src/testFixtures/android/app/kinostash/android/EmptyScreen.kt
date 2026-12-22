package app.kinostash.android

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.test.core.app.ApplicationProvider
import org.junit.rules.ExternalResource
import org.robolectric.Shadows.shadowOf

/**
 * For tests that show one screen by itself, in an empty activity. Only debug builds declare that
 * one, and GitHub tests the release build, so it's declared here. Goes before the rule that opens
 * it: `@get:Rule(order = 0)`.
 */
class EmptyScreen : ExternalResource() {
    override fun before() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
    }
}
