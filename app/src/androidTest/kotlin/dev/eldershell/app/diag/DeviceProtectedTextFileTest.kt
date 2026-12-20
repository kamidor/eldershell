package dev.eldershell.app.diag

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The archive's real file, under its own name so the app's archive is not touched. */
@RunWith(AndroidJUnit4::class)
class DeviceProtectedTextFileTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = DeviceProtectedTextFile(context, FILE)

    @Before
    @After
    fun clean() {
        file.delete()
    }

    @Test(timeout = 10_000)
    fun writesReadsAndDeletes() {
        assertNull(file.read())
        val text = EventArchive.format(
            ArchiveState(
                3,
                listOf(ArchiveEntry.Event(LoggedEvent(1, 2, 3, EventKind.BOOT, "locked äö", seq = 3))),
            ),
        )
        assertTrue(file.write(text))
        assertEquals(text, file.read())
        assertTrue(file.write("a1\t0"))
        assertEquals("a1\t0", DeviceProtectedTextFile(context, FILE).read())
        assertTrue(file.delete())
        assertNull(file.read())
    }

    @Test(timeout = 10_000)
    fun anOversizedFileReadsAsMissing() {
        assertTrue(file.write("a1\t0\n" + "x".repeat(100)))
        assertNull(DeviceProtectedTextFile(context, FILE, maxBytes = 50).read())
        assertEquals(105, DeviceProtectedTextFile(context, FILE, maxBytes = 1000).read()!!.length)
    }

    @Test(timeout = 10_000)
    fun aFailingWriteReturnsFalseAndLeavesNothingBehind() {
        // A plain file where the directory should be: the write itself fails (like a full or broken storage).
        val blocker = File(context.createDeviceProtectedStorageContext().filesDir, BLOCKER)
        try {
            blocker.parentFile?.mkdirs()
            blocker.writeText("x")
            assertTrue(blocker.isFile)
            val inside = DeviceProtectedTextFile(context, "$BLOCKER/archive")
            assertFalse(inside.write("a1\t0"))
            assertNull(inside.read())
        } finally {
            blocker.delete()
        }
    }

    private companion object {
        const val FILE = "events_archive_test"
        const val BLOCKER = "events_archive_test_blocker"
    }
}
