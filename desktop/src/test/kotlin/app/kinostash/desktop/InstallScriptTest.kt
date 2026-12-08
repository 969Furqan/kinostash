package app.kinostash.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallScriptTest {
    private val s = DesktopUpdates.script(4242, "C:\\u\\K.msi", "C:\\u\\install.log", "C:\\u\\install-failed.txt", "C:\\Program Files\\Kinostash\\Kinostash.exe")

    @Test fun waitsForTheAppToExitBeforeInstalling() {
        assertTrue(s.indexOf("PID eq 4242") in 0 until s.indexOf("msiexec"))
    }

    @Test fun retriesAndRecordsFailure() {
        assertTrue("if %tries% geq 3 goto failed" in s)
        assertTrue("echo %code%>\"C:\\u\\install-failed.txt\"" in s)
        assertTrue("\"%code%\"==\"3010\"" in s) // success, reboot later
    }

    @Test fun relaunchesOnlyWhenAsked() {
        assertTrue(s.trimEnd().endsWith("start \"\" \"C:\\Program Files\\Kinostash\\Kinostash.exe\""))
        assertFalse("start \"\"" in DesktopUpdates.script(1, "a.msi", "l", "f", null))
    }

    @Test fun explainsInstallerErrors() {
        assertTrue("another installation" in DesktopUpdates.installError("1618"))
        assertTrue("error 42" in DesktopUpdates.installError("42"))
    }
}
