package app.kinostash.android

import app.kinostash.android.update.VersionCodes
import org.junit.Assert.assertEquals
import org.junit.Test

class VersionCodeBuildTest {
    @Test fun builtCodeFollowsTheSharedRule() {
        assertEquals(VersionCodes.android(BuildConfig.VERSION_NAME), BuildConfig.VERSION_CODE)
    }
}
