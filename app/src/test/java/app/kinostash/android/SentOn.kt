package app.kinostash.android

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.ui.LinkActivity
import app.kinostash.android.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/** What reaches the main page when another app sends [intent]: links and messages come through a page of their own. */
internal fun sentOn(intent: Intent): Intent {
    val app = ApplicationProvider.getApplicationContext<Application>()
    Robolectric.buildActivity(LinkActivity::class.java, intent.setClass(app, LinkActivity::class.java)).use { page ->
        page.create()
        assertTrue("it goes away at once", page.get().isFinishing)
        return shadowOf(page.get()).nextStartedActivity.also { assertEquals(ComponentName(app, MainActivity::class.java), it.component) }
    }
}
