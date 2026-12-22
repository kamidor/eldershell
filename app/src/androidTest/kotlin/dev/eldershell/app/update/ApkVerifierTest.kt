package dev.eldershell.app.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The verifier against real APK files (built by the Gradle task updateFixtures) and the real installed app (the
 * debug build under test: debuggable and testOnly, signed with the debug key).
 */
@RunWith(AndroidJUnit4::class)
class ApkVerifierTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val verifier = ApkVerifier(app)

    private fun fixture(name: String): File {
        val file = File(app.cacheDir, "fixture-$name.apk")
        instrumentation.context.assets.open("$name.apk").use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    @Test
    fun sameKeyNewerVersionIsAccepted() {
        assertNull(verifier.verify(fixture("newer"), 1_000_000))
        assertNull(verifier.verify(fixture("newer"), null))
        // The installed build is debuggable and testOnly, so a debug candidate is accepted too.
        assertNull(verifier.verify(fixture("newer_debuggable"), 1_000_000))
    }

    @Test
    fun otherKeyIsRefused() {
        assertEquals(ApkProblem.SIGNER, verifier.verify(fixture("other_key"), 1_000_000))
    }

    @Test
    fun lowerVersionIsRefused() {
        assertEquals(ApkProblem.NOT_NEWER, verifier.verify(fixture("lower"), null))
        assertEquals(ApkProblem.VERSION_MISMATCH, verifier.verify(fixture("lower"), 1_000_000))
    }

    @Test
    fun otherPackageIsRefused() {
        assertEquals(ApkProblem.PACKAGE, verifier.verify(fixture("other_package"), 1_000_000))
    }

    @Test
    fun versionMustMatchTheAssetName() {
        assertEquals(ApkProblem.VERSION_MISMATCH, verifier.verify(fixture("newer"), 999_999))
    }

    @Test
    fun unsignedAndGarbageAreRefused() {
        val unsigned = verifier.verify(fixture("unsigned"), 1_000_000)
        assertTrue("$unsigned", unsigned == ApkProblem.UNSIGNED || unsigned == ApkProblem.UNPARSEABLE)
        val garbage = File(app.cacheDir, "garbage.apk").apply { writeText("not an apk") }
        assertEquals(ApkProblem.UNPARSEABLE, verifier.verify(garbage, null))
        assertEquals(ApkProblem.UNPARSEABLE, verifier.verify(File(app.cacheDir, "missing.apk"), null))
    }

    @Test
    fun installedFactsAreThoseOfTheDebugBuild() {
        val facts = verifier.installedFacts()!!
        assertEquals(app.packageName, facts.packageName)
        assertTrue(facts.debuggable)
        assertTrue(facts.signers.isNotEmpty())
        assertEquals(facts.signers.toList(), facts.history.takeLast(1))
    }

    @Test
    fun archiveFactsAreReadFromTheApk() {
        val installed = verifier.installedFacts()!!
        val newer = verifier.archiveFacts(fixture("newer"))!!
        assertEquals("dev.eldershell.app", newer.packageName)
        assertEquals(1_000_000L, newer.versionCode)
        assertEquals(installed.signers, newer.signers)
        assertEquals(installed.signers.toList(), newer.history)
        assertFalse(newer.multipleSigners)
        assertFalse(newer.debuggable)
        assertFalse(newer.testOnly)
        val debug = verifier.archiveFacts(fixture("newer_debuggable"))!!
        assertTrue(debug.debuggable)
        assertTrue(debug.testOnly)
        val other = verifier.archiveFacts(fixture("other_key"))!!
        assertEquals(1, other.signers.size)
        assertNotEquals(installed.signers, other.signers)
        assertEquals("dev.eldershell.fixture", verifier.archiveFacts(fixture("other_package"))!!.packageName)
        assertEquals(1L, verifier.archiveFacts(fixture("lower"))!!.versionCode)
        val unsigned = verifier.archiveFacts(fixture("unsigned"))
        assertTrue(unsigned == null || unsigned.signers.isEmpty())
    }

    @Test
    fun aKeyRotationIsRefusedEvenToTheInstalledKey() {
        // Signed with the installed (debug) key, but after a rotation from another key: a different lineage.
        val rotated = verifier.archiveFacts(fixture("rotated"))!!
        val installed = verifier.installedFacts()!!
        assertEquals(installed.signers, rotated.signers)
        assertEquals(2, rotated.history.size)
        assertEquals(installed.signers.toList(), rotated.history.takeLast(1))
        assertEquals(ApkProblem.SIGNER_LINEAGE, verifier.verify(fixture("rotated"), 1_000_000))
    }

    @Test
    fun multipleSignersAreRefused() {
        val two = verifier.archiveFacts(fixture("two_signers"))!!
        assertTrue(two.multipleSigners)
        assertEquals(2, two.signers.size)
        assertTrue(two.signers.containsAll(verifier.installedFacts()!!.signers))
        assertEquals(ApkProblem.SIGNER, verifier.verify(fixture("two_signers"), 1_000_000))
    }

    @Test
    fun twoCandidatesAtTheSamePathAreReadEachOnItsOwn() {
        // The updater writes every candidate to the same file: nothing of the previous one may be read again.
        val path = File(app.cacheDir, "same-path.apk")
        fun put(name: String) {
            path.delete()
            instrumentation.context.assets.open("$name.apk").use { input ->
                path.outputStream().use { input.copyTo(it) }
            }
        }
        put("newer")
        assertFalse(verifier.archiveFacts(path)!!.debuggable)
        put("newer_debuggable")
        assertTrue(verifier.archiveFacts(path)!!.debuggable)
        assertTrue(verifier.archiveFacts(path)!!.testOnly)
        put("newer")
        assertFalse(verifier.archiveFacts(path)!!.debuggable)
        put("lower")
        val lower = verifier.archiveFacts(path)!!
        assertEquals(1L, lower.versionCode)
        assertFalse(lower.debuggable)
    }
}
