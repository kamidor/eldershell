package dev.eldershell.app

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.eldershell.app.settings.SettingsDocuments
import dev.eldershell.app.settings.SettingsTransfer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reading and writing a settings document through the real ContentResolver, on file Uris in the app's cache. */
@RunWith(AndroidJUnit4::class)
class SettingsDocumentsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val dir = File(context.cacheDir, "settings-documents-test").apply { mkdirs() }

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun uri(name: String) = Uri.fromFile(File(dir, name))

    @Test
    fun writtenTextReadsBackExactly() {
        val text = "# ElderShell settings, app x, schema 1\nmin_ring_volume_percent=50\nschema_version=1\n"
        assertTrue(SettingsDocuments.write(resolver, uri("a.txt"), text))
        assertArrayEquals(text.toByteArray(Charsets.UTF_8), SettingsDocuments.read(resolver, uri("a.txt")))
    }

    @Test
    fun writingReplacesALongerOldContent() {
        File(dir, "b.txt").writeText("x".repeat(5_000))
        assertTrue(SettingsDocuments.write(resolver, uri("b.txt"), "short\n"))
        assertEquals("short\n", File(dir, "b.txt").readText())
    }

    @Test
    fun aLargeFileIsReadOnlyUpToTheLimitPlusOne() {
        File(dir, "c.txt").writeBytes(ByteArray(SettingsTransfer.MAX_BYTES * 4) { 'a'.code.toByte() })
        val bytes = SettingsDocuments.read(resolver, uri("c.txt"))!!
        assertEquals(SettingsTransfer.MAX_BYTES + 1, bytes.size)
        assertEquals(
            SettingsTransfer.Refusal.TOO_LARGE,
            (SettingsTransfer.parse(bytes) as SettingsTransfer.Parsed.Refused).reason,
        )
    }

    @Test
    fun failuresAreNullOrFalseNeverAThrow() {
        assertNull(SettingsDocuments.read(resolver, uri("missing.txt")))
        assertNull(SettingsDocuments.read(resolver, Uri.parse("content://dev.eldershell.nothing/x")))
        assertFalse(SettingsDocuments.write(resolver, Uri.fromFile(File(dir, "no/such/dir/d.txt")), "x"))
        assertFalse(SettingsDocuments.write(resolver, Uri.parse("content://dev.eldershell.nothing/x"), "x"))
    }
}
