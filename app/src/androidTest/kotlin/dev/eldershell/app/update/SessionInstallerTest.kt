package dev.eldershell.app.update

import android.content.pm.PackageInstaller
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import java.io.File

/**
 * The installer session's Android wiring on the UI test emulator, which is never Device Owner: so a session is
 * prepared and abandoned but never committed (a commit would ask the user to confirm). The silent commit and the
 * update that follows it are covered by the acceptance script (checks 12a and 12b, scripts/acceptance.sh).
 */
@RunWith(AndroidJUnit4::class)
class SessionInstallerTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(120)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val installer = SessionInstaller(app)
    private val packageInstaller: PackageInstaller = app.packageManager.packageInstaller

    private fun fixture(name: String): File {
        val file = File(app.cacheDir, "session-fixture-$name.apk")
        instrumentation.context.assets.open("$name.apk").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    /** The system drops an abandoned session from its list on its own thread. */
    private fun waitUntilGone(id: Int) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (id in installer.ownSessions() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        assertFalse("session $id still listed: ${installer.ownSessions()}", id in installer.ownSessions())
    }

    /** The bytes the session holds as base.apk. */
    private fun stagedBytes(id: Int): ByteArray = packageInstaller.openSession(id).use { session ->
        session.openRead("base.apk").use { it.readBytes() }
    }

    private fun installedCode() = app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode

    @Test
    fun prepareWritesTheApkIntoASessionOfTheOwnPackageAndAbandonRemovesIt() {
        val apk = fixture("newer")
        val codeBefore = installedCode()
        val id = installer.prepare(apk)
        try {
            assertTrue(id in installer.ownSessions())
            val info = packageInstaller.getSessionInfo(id)
            assertNotNull(info)
            assertEquals(app.packageName, info!!.appPackageName)
            assertEquals(apk.length(), info.size)
            assertTrue("the staged bytes differ from the APK", stagedBytes(id).contentEquals(apk.readBytes()))
            assertFalse(info.isCommitted)
            // Prepared, not committed: nothing has been installed.
            assertEquals(codeBefore, installedCode())
        } finally {
            installer.abandon(id)
        }
        waitUntilGone(id)
        assertNull(packageInstaller.getSessionInfo(id))
        assertFalse(installer.isActive(id))
        assertEquals(codeBefore, installedCode())
    }

    @Test
    fun anApkOfAnotherPackageIsStillPreparedAsASessionOfTheOwnPackage() {
        // Only prepared here, never committed: whether the file fits the package is the system's check at commit.
        val apk = fixture("other_package")
        val id = installer.prepare(apk)
        try {
            assertTrue(stagedBytes(id).contentEquals(apk.readBytes()))
            assertEquals(app.packageName, packageInstaller.getSessionInfo(id)!!.appPackageName)
        } finally {
            installer.abandon(id)
        }
        waitUntilGone(id)
    }

    @Test
    fun aFileThatCannotBeReadLeavesNoSessionBehind() {
        val before = installer.ownSessions().toSet()
        try {
            installer.prepare(File(app.cacheDir, "no-such-file.apk"))
            fail("prepare must throw for a missing file")
        } catch (e: java.io.IOException) {
            // The caller records the failure; the half-made session was abandoned.
        }
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (installer.ownSessions().toSet() != before && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50)
        assertEquals(before, installer.ownSessions().toSet())
    }

    @Test
    fun abandonNeverThrowsAndAnUnknownSessionIsNotActive() {
        for (id in listOf(-1, 0, 987_654_321, Int.MAX_VALUE, Int.MIN_VALUE)) {
            installer.abandon(id)
            assertFalse(installer.isActive(id))
        }
        // Twice for a real one.
        val id = installer.prepare(fixture("lower"))
        installer.abandon(id)
        installer.abandon(id)
        waitUntilGone(id)
    }
}
