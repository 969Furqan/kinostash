package app.kinostash.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** (That it really updates is tried on Windows itself: see .github/windows-ui-check.) */
class InstallScriptTest {
    private val s = DesktopUpdates.script(4242)
    private val exe = "D:\\Zoë's & Tom\\Kinostash\\Kinostash.exe"

    @Test fun waitsForTheAppToExitBeforeInstalling() {
        assertTrue(s.indexOf("PID eq 4242") in 0 until s.indexOf("msiexec"))
    }

    @Test fun retriesAndRecordsFailure() {
        assertTrue("if %tries% geq 3 goto failed" in s)
        assertTrue(">\"%KS_FAILED%\" echo %code%" in s)
        assertTrue("\"%code%\"==\"3010\"" in s) // success, reboot later
    }

    @Test fun relaunchesOnlyWhenAsked() {
        assertEquals(exe, DesktopUpdates.paths(File("k.msi"), exe, relaunch = true)["KS_START"])
        assertFalse("KS_START" in DesktopUpdates.paths(File("k.msi"), exe, relaunch = false))
        assertTrue("if defined KS_START" in s)
    }

    /** Installed as it was closed: the new version prepares its first start, also after an attempt that failed (then it's the old one's, and does no harm). */
    @Test fun getsTheNextStartReady() {
        assertEquals(exe, DesktopUpdates.paths(File("k.msi"), exe, relaunch = false)["KS_EXE"])
        assertFalse("it starts anyway", "KS_EXE" in DesktopUpdates.paths(File("k.msi"), exe, relaunch = true))
        assertTrue(s.lines().last { it.isNotBlank() }.endsWith("%KS_EXE%\" ${ClassArchive.MAKE}"))
    }

    @Test fun namesInOtherAlphabetsStayOutOfTheScript() {
        assertTrue("a batch file isn't read as UTF-8", s.all { it.code < 128 })
        assertFalse("no place is written in it", Regex("""[A-Za-z]:\\\\""").containsMatchIn(s))
        // Everything it's told, it uses, and the other way round.
        val used = Regex("KS_[A-Z]+").findAll(s).map { it.value }.toSet()
        assertEquals(used, DesktopUpdates.paths(File("k.msi"), exe, relaunch = true).keys + DesktopUpdates.paths(File("k.msi"), exe, relaunch = false).keys)
    }

    @Test fun theNewVersionGoesWhereTheOldOneWas() {
        assertEquals("INSTALLDIR=\"D:\\Zoë's & Tom\\Kinostash\"", DesktopUpdates.paths(File("k.msi"), exe, relaunch = false)["KS_WHERE"])
        assertFalse("not run as installed", "KS_WHERE" in DesktopUpdates.paths(File("k.msi"), null, relaunch = false))
    }

    @Test fun theInstallerIsKeptOutOfTheFolderItEmpties() {
        val local = File("/x/Local")
        assertFalse(cacheFolder(local.path).startsWith(File(local, "Kinostash")))
        assertEquals(local, cacheFolder(local.path).parentFile)
    }

    @Test fun explainsInstallerErrors() {
        assertTrue("another installation" in DesktopUpdates.installError("1618"))
        assertTrue("error 42" in DesktopUpdates.installError("42"))
    }
}
