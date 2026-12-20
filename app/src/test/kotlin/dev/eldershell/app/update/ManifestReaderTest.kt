package dev.eldershell.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** The binary manifest reader against the real APK fixtures (aapt2 output, built by the Gradle task updateFixtures). */
class ManifestReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixtures = File(checkNotNull(System.getProperty("eldershell.updateFixtures")) { "no fixtures" })

    private fun apk(name: String) = File(fixtures, "$name.apk")

    private fun manifestBytes(name: String): ByteArray =
        ZipFile(apk(name)).use { z -> z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes() }

    @Test
    fun readsTheRealManifests() {
        assertEquals(ManifestInfo("dev.eldershell.app", 1_000_000, false, false), ManifestReader.fromApk(apk("newer")))
        assertEquals(
            ManifestInfo("dev.eldershell.app", 1_000_000, true, true),
            ManifestReader.fromApk(apk("newer_debuggable")),
        )
        assertEquals(ManifestInfo("dev.eldershell.app", 1, false, false), ManifestReader.fromApk(apk("lower")))
        assertEquals("dev.eldershell.fixture", ManifestReader.fromApk(apk("other_package"))?.packageName)
        // The signature does not matter here: the unsigned one reads the same.
        assertEquals(ManifestReader.fromApk(apk("newer")), ManifestReader.fromApk(apk("unsigned")))
    }

    @Test
    fun readsTheUpdateRepositoryOnlyDirectlyUnderTheApplication() {
        assertEquals("owner/repo", ManifestReader.fromApk(apk("repository"))?.updateRepository)
        assertEquals("", ManifestReader.fromApk(apk("repository_empty"))?.updateRepository)
        assertNull(ManifestReader.fromApk(apk("newer"))!!.updateRepository)
        // Inside an activity it is not the build's: absent.
        assertNull(ManifestReader.fromApk(apk("repository_elsewhere"))!!.updateRepository)
        // Twice: the manifest is unreadable.
        assertNull(ManifestReader.fromApk(apk("repository_twice")))
    }

    @Test
    fun aFlagIsFalseOnlyAsALiteralFalse() {
        val bytes = manifestBytes("newer")
        val info = ManifestReader.parse(bytes)!!
        assertFalse(info.debuggable)
        // The same manifest with the debuggable value turned into a reference (type 0x01): counts as set.
        val patched = patchAttribute(bytes, DEBUGGABLE, type = 0x01, data = 0x7f050001)
        assertTrue(ManifestReader.parse(patched)!!.debuggable)
        // A boolean "true" written as 0xffffffff, and as any other non-zero value: set.
        assertTrue(ManifestReader.parse(patchAttribute(bytes, DEBUGGABLE, type = 0x12, data = 1))!!.debuggable)
        assertFalse(ManifestReader.parse(patchAttribute(bytes, DEBUGGABLE, type = 0x12, data = 0))!!.debuggable)
        // Zero, but not a boolean (a string index 0, a reference 0): set.
        assertTrue(ManifestReader.parse(patchAttribute(bytes, DEBUGGABLE, type = 0x03, data = 0))!!.debuggable)
        assertTrue(ManifestReader.parse(patchAttribute(bytes, DEBUGGABLE, type = 0x01, data = 0))!!.debuggable)
    }

    @Test
    fun theRootMustBeTheManifestElement() {
        // The root element renamed to the name of the second element (application): unreadable.
        val bytes = manifestBytes("newer")
        val starts = startElements(bytes)
        val copy = bytes.copyOf()
        putU32(copy, starts[0] + 4, u32(bytes, starts[1] + 4))
        assertNull(ManifestReader.parse(copy))
    }

    @Test
    fun aFlagGivenTwiceIsSetIfEitherIs() {
        // A hand-made manifest with debuggable twice on <application>, false then true.
        val bytes = patchAttribute(manifestBytes("newer_debuggable"), DEBUGGABLE, type = 0x12, data = 0)
        assertFalse(ManifestReader.parse(bytes)!!.debuggable)
        val twice = renameAttribute(bytes, from = TEST_ONLY, to = DEBUGGABLE)
        assertTrue(ManifestReader.parse(twice)!!.debuggable)
    }

    @Test
    fun onlyAWholeDocumentWithOneRootIsRead() {
        // Every element closed, and one <manifest> only.
        val bytes = manifestBytes("newer")
        val chunks = chunks(bytes)
        val ends = chunks.filter { it.first == 0x0103 }
        val rootEnd = ends.last()
        val firstStart = chunks.first { it.first == 0x0102 }
        // The splice itself keeps a readable manifest readable.
        assertEquals(ManifestReader.parse(bytes), ManifestReader.parse(splice(bytes, rootEnd.second, 0, ByteArray(0))))
        // The root left open (its end element removed): unreadable.
        assertNull(ManifestReader.parse(splice(bytes, rootEnd.second, rootEnd.third, ByteArray(0))))
        // A second root after the first one: unreadable.
        val root = bytes.copyOfRange(firstStart.second, rootEnd.second + rootEnd.third)
        assertNull(ManifestReader.parse(splice(bytes, rootEnd.second + rootEnd.third, 0, root)))
    }

    @Test
    fun everyTruncationIsUnreadableAndNothingThrows() {
        for (name in listOf("newer", "newer_debuggable")) {
            val bytes = manifestBytes(name)
            for (length in 0 until bytes.size) {
                val result = ManifestReader.parse(bytes.copyOf(length))
                // Unreadable, or (cut after everything that matters) the same facts: never other flags.
                if (result != null) assertEquals(name, ManifestReader.parse(bytes)!!.copy(), result)
            }
        }
    }

    @Test(timeout = 60_000)
    fun flippedBytesTerminateWithoutThrowing() {
        val bytes = manifestBytes("newer_debuggable")
        val random = Random(42)
        repeat(20_000) {
            val copy = bytes.copyOf()
            repeat(1 + random.nextInt(4)) { copy[random.nextInt(copy.size)] = random.nextInt(256).toByte() }
            ManifestReader.parse(copy)
        }
        // Hostile sizes: a chunk of size 0 (no progress), a string pool claiming 2^31 strings, a huge document size.
        assertNull(ManifestReader.parse(bytes.copyOf().also { putU32(it, 12, 0) }))
        assertNull(ManifestReader.parse(bytes.copyOf().also { putU32(it, 16, 0x7fffffff) }))
        assertNull(ManifestReader.parse(bytes.copyOf().also { putU32(it, 4, 0x7fffffff) }))
    }

    @Test
    fun missingDuplicatedOrOversizedManifestsAreUnreadable() {
        val manifest = manifestBytes("newer")
        fun zip(vararg entries: Pair<String, ByteArray>): File = tmp.newFile().also { f ->
            ZipOutputStream(f.outputStream()).use { z ->
                for ((n, b) in entries) {
                    z.putNextEntry(ZipEntry(n))
                    z.write(b)
                    z.closeEntry()
                }
            }
        }
        assertEquals("dev.eldershell.app", ManifestReader.fromApk(zip("AndroidManifest.xml" to manifest))?.packageName)
        assertNull(ManifestReader.fromApk(zip("other.xml" to manifest)))
        // A readable manifest followed by padding beyond the cap: refused for its size alone.
        assertEquals("dev.eldershell.app", ManifestReader.parse(manifest + ByteArray(1024))?.packageName)
        assertNull(
            ManifestReader.fromApk(
                zip("AndroidManifest.xml" to manifest + ByteArray(ManifestReader.MAX_MANIFEST_BYTES)),
            ),
        )
        // Two entries named AndroidManifest.xml (the second one renamed in the zip's bytes): unreadable.
        val twice = zip("AndroidManifest.xml" to manifest, "AndroidManifest.xmZ" to manifest)
        val raw = twice.readBytes()
        val from = "AndroidManifest.xmZ".toByteArray()
        var i = 0
        while (i <= raw.size - from.size) {
            if ((from.indices).all { raw[i + it] == from[it] }) raw[i + from.size - 1] = 'l'.code.toByte()
            i++
        }
        twice.writeBytes(raw)
        assertNull(ManifestReader.fromApk(twice))
        assertNull(ManifestReader.fromApk(tmp.newFile().apply { writeText("not a zip") }))
        assertNull(ManifestReader.fromApk(File(tmp.root, "missing.apk")))
    }

    /** Sets type and data of the first attribute with resource id [id] (located through the resource map). */
    private fun patchAttribute(bytes: ByteArray, id: Int, type: Int, data: Int): ByteArray {
        val copy = bytes.copyOf()
        var pos = u16(copy, 2)
        var mapStart = 0
        var mapCount = 0
        while (pos < copy.size) {
            val chunkType = u16(copy, pos)
            val header = u16(copy, pos + 2)
            val size = u32(copy, pos + 4)
            if (chunkType == 0x0180) {
                mapStart = pos + header
                mapCount = (size - header) / 4
            }
            if (chunkType == 0x0102) {
                val ext = pos + header
                val start = u16(copy, ext + 8)
                val stride = u16(copy, ext + 10)
                val count = u16(copy, ext + 12)
                for (i in 0 until count) {
                    val a = ext + start + i * stride
                    val name = u32(copy, a + 4)
                    if (name < mapCount && u32(copy, mapStart + name * 4) == id) {
                        copy[a + 15] = type.toByte()
                        putU32(copy, a + 16, data)
                        return copy
                    }
                }
            }
            pos += size
        }
        error("attribute not found")
    }

    /** Gives the first attribute with resource id [from] the name of the one with id [to] (same element). */
    private fun renameAttribute(bytes: ByteArray, from: Int, to: Int): ByteArray {
        val copy = bytes.copyOf()
        var pos = u16(copy, 2)
        var mapStart = 0
        var mapCount = 0
        while (pos < copy.size) {
            val header = u16(copy, pos + 2)
            val size = u32(copy, pos + 4)
            if (u16(copy, pos) == 0x0180) {
                mapStart = pos + header
                mapCount = (size - header) / 4
            }
            if (u16(copy, pos) == 0x0102) {
                val ext = pos + header
                val attrs = (0 until u16(copy, ext + 12)).map { ext + u16(copy, ext + 8) + it * u16(copy, ext + 10) }
                fun id(a: Int) = u32(copy, a + 4).let { if (it < mapCount) u32(copy, mapStart + it * 4) else 0 }
                val source = attrs.firstOrNull { id(it) == from }
                val target = attrs.firstOrNull { id(it) == to }
                if (source != null && target != null) {
                    putU32(copy, source + 4, u32(copy, target + 4))
                    return copy
                }
            }
            pos += size
        }
        error("attributes not found")
    }

    /** (type, offset, size) of every chunk of the document. */
    private fun chunks(bytes: ByteArray): List<Triple<Int, Int, Int>> {
        val out = mutableListOf<Triple<Int, Int, Int>>()
        var pos = u16(bytes, 2)
        while (pos < u32(bytes, 4)) {
            out += Triple(u16(bytes, pos), pos, u32(bytes, pos + 4))
            pos += u32(bytes, pos + 4)
        }
        return out
    }

    /** [bytes] with [remove] bytes at [at] replaced by [insert], the document size fixed. */
    private fun splice(bytes: ByteArray, at: Int, remove: Int, insert: ByteArray): ByteArray {
        val out = bytes.copyOfRange(0, at) + insert + bytes.copyOfRange(at + remove, bytes.size)
        putU32(out, 4, u32(bytes, 4) - remove + insert.size)
        return out
    }

    /** Offsets of the attribute extensions (name at +4) of every START_ELEMENT chunk. */
    private fun startElements(bytes: ByteArray): List<Int> {
        val out = mutableListOf<Int>()
        var pos = u16(bytes, 2)
        while (pos < bytes.size) {
            if (u16(bytes, pos) == 0x0102) out += pos + u16(bytes, pos + 2)
            pos += u32(bytes, pos + 4)
        }
        return out
    }

    private fun u16(b: ByteArray, p: Int) = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)

    private fun u32(b: ByteArray, p: Int) = u16(b, p) or (u16(b, p + 2) shl 16)

    private fun putU32(b: ByteArray, p: Int, v: Int) {
        for (i in 0 until 4) b[p + i] = (v shr (8 * i)).toByte()
    }

    private companion object {
        const val DEBUGGABLE = 0x0101000f
        const val TEST_ONLY = 0x01010272
    }
}
