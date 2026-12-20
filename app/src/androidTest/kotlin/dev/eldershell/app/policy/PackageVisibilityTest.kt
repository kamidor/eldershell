package dev.eldershell.app.policy

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream

/**
 * The uninstall sweep and the clean-up of an earlier version's hidden apps need to see packages without a launcher
 * activity. Without QUERY_ALL_PACKAGES such a package reads as "not installed" and is never cleaned up.
 */
@RunWith(AndroidJUnit4::class)
class PackageVisibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Asks the shell, which sees every package. */
    private fun installedPerShell(pkg: String): Boolean {
        val fd = instrumentation.uiAutomation.executeShellCommand("pm path $pkg")
        val out = FileInputStream(fd.fileDescriptor).use { it.readBytes().decodeToString() }
        fd.close()
        return out.contains("package:")
    }

    @Test
    fun packageWithoutLauncherActivityIsVisible() {
        // On the Android 15 google_apis images: a content provider app without any launcher activity, not force
        // queryable (checked with `dumpsys package queries`).
        val pkg = "com.android.bookmarkprovider"
        assumeTrue("$pkg is not on this image", installedPerShell(pkg))
        val pm = instrumentation.targetContext.packageManager
        assertTrue("$pkg is installed but not visible to the app", isPackagePresent(pm, pkg))
    }
}
